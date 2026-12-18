# ProMarker CLI と MCP

ツールは [tools/promarker-workspace](../../tools/promarker-workspace/) にある。CLI は Python 3.9 以降の標準ライブラリを使う。MCP は Python 3.13 と MCP SDK 1.30.0 で確認した。macOS と Linux 向け。サーバー側の入力検査にはこの変更で追加した POST `apps/mste/api/validate` が必要。

## 接続

以下は Bash の例。URL は API のコンテキストパスまで含める。リモート接続は HTTPS、HTTP はループバックのみ。トークンは認証済みの環境からシークレットとして渡す。引数やリポジトリに保存しない。ファイル生成は指定ディレクトリに新規 ZIP を作る。

```bash
cd tools/promarker-workspace
export PROMARKER_URL='http://127.0.0.1:53097/mipla2'
export PROMARKER_OUTPUT="$(mktemp -d)"
read -rs -p 'Bearer token > ' PROMARKER_TOKEN
export PROMARKER_TOKEN
```

## 検索、入力確認、生成

コマンド1回につき標準入力からJSONオブジェクトを1件読み、標準出力にJSONを1件返す。検索結果の id と latestSerial を確認してから版を指定する。自動的に別の版を選ぶことはない。

```bash
echo '{"query":"boundary"}' | python3 -I promarker.py search
echo '{"id":"/samples/python-boundary","serial":"261218A"}' | python3 -I promarker.py describe
request='{"id":"/samples/python-boundary","serial":"261218A","inputs":{"forbidden":"sqlite3"}}'
echo "$request" | python3 -I promarker.py validate &&
  echo "$request" | python3 -I promarker.py generate > "$PROMARKER_OUTPUT/result.json"
```

| 操作 | 入力 | 成功時の data |
| --- | --- | --- |
| search | 任意の query。空なら全件 | stencils。ID、名前、説明、カテゴリ名の部分一致 |
| describe | id、serial | id、serial、利用可能な serials、既定値や検証規則を含む inputs |
| validate | id、serial、任意の inputs オブジェクト | id、serial、valid。テンプレート展開と成果物登録は行わない |
| generate | validate と同じ | id、serial、stencilSha256、archive、archiveSha256、files の相対パスとハッシュ |

入力項目は describe にある ID をキーにする。ファイル入力にはアップロード済みファイルの ID を使う。未知の項目や版指定の上書きは拒否する。validate は参照先の Excel も読み込む。生成時は同じ検査を再実行する。生成時だけ発生するテンプレートエラーもある。

成功時は `{"version":1,"ok":true,"exitCode":0,"data":{...}}`、失敗時は `{"version":1,"ok":false,"exitCode":1,"error":"..."}` の形式。CLI の終了コードは exitCode と同じ。HTTP 200 でも errors があれば失敗。

| 終了コード | 意味 |
| --- | --- |
| 0 | 成功 |
| 1 | 入力・版・業務エラー、HTTP 400・404・422 |
| 2 | コマンド・JSON・接続設定・出力先の指定不備 |
| 3 | 認証・認可エラー（401・403） |
| 4 | 通信・応答形式・ZIPの検査エラー、その他のHTTPエラー |
| 5 | ローカル書き込み失敗 |

## 適用前の確認

生成は自動展開やコード実行をしない。表示された ZIP を [workspace.py](../../tools/promarker-workspace/README.md) に渡す。以下は上記のサンプルが成功した場合の例。inputs.json には inputs のオブジェクトだけを入れる。入力に秘密情報が含まれる場合は保管と削除に注意する。

```bash
result="$PROMARKER_OUTPUT/result.json"
archive=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["data"]["archive"])' "$result")
digest=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["data"]["stencilSha256"])' "$result")
echo '{"forbidden":"sqlite3"}' > "$PROMARKER_OUTPUT/inputs.json"
args=("$archive" --root /path/to/checkout --id /samples/python-boundary --serial 261218A
      --inputs "$PROMARKER_OUTPUT/inputs.json" --digest "$digest"
      --source ../../backend/src/main/resources/promarker/stencil/samples/samples/python-boundary/261218A)
python3 -I workspace.py plan "${args[@]}"
```

plan の archive_sha256 と生成時の archiveSha256 を照合し、差分をレビューしてから apply に承認値を渡す。既存ファイルの上書きはできない。生成処理はエディタで読める UTF-8 版の内容を前後で照合するため、一覧・版の読取権限と生成・ダウンロード権限が必要。ハッシュには版外の親設定は含まれない。ZIP の上限は 32 MiB、512 エントリ。

## MCP ホストへの登録

```bash
python3.13 -m venv /path/to/promarker-venv
/path/to/promarker-venv/bin/python -m pip install -r requirements-mcp.txt
```

ホストの stdio サーバー設定に以下を登録し、接続の節の3環境変数をホストからプロセスへ渡す。パスは絶対パスに置き換える。

```json
{
  "mcpServers": {
    "promarker": {
      "command": "/path/to/promarker-venv/bin/python",
      "args": ["-I", "/path/to/mirelplatform/tools/promarker-workspace/promarker_mcp.py"]
    }
  }
}
```

ツール名と引数は CLI と共通。結果は structuredContent とテキストに返し、失敗時は isError を立てる。MCP の引数スキーマ違反は SDK が処理する。ツール引数から接続先、認証情報、書き込み先を指定できない。ワークスペースへの適用は承認後にローカルで行う。

## 試験

専用の検証用サーバーとテスト用トークンを使う。実API試験は生成ファイルをサーバーに登録する。PROMARKER_LIVE を省略すると実APIの試験をスキップする。

```bash
PROMARKER_LIVE=1 PROMARKER_MCP_TEST=1 /path/to/promarker-venv/bin/python -B -m unittest discover -v
```
