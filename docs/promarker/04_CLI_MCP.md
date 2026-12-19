# ProMarker を共通 MCP から使う

構造化入力を使用する場合は [オブジェクト・配列・Excel の指定方法](05_STRUCTURED_INPUTS.md) を参照する。

CLI と MCP ホストは同じ Streamable HTTP エンドポイントに接続する。CLI は Python 3.13 と [MCP SDK](../../tools/mcp/requirements.txt) を使う。以下はリポジトリのルートで実行する。サーバーの既定設定では MCP と生成は無効。

## 画面から接続情報を確認する

ProMarker ワークスペースまたはステンシル管理の「MCP」を開く。サーバー有効時には公開 URL をコピーして登録済みの MCP ホストに設定できる。「接続を管理」は既存の同意と接続を確認・解除する画面を開く。新しい接続の認可は各ホストから開始する。

ツール呼び出し例は `tools/call` の `params` に相当する。未選択時は `promarker_search`、選択時は対象の ID と版を指定した `promarker_describe` をコピーできる。フォームの入力値や認証情報は含めない。この操作で版を公開したり権限を付与したりすることはない。

## 管理者の設定

[起動・公開許可の手順](../platform/mcp/README.md) に沿って対象の利用者、テナント、クライアント、ステンシル版を登録する。読み取り用の promarker:read は検索、詳細、入力検証に使える。

生成を許可する場合は、次の順に設定する。

1. スキーマ所有者が [generation.sql](../../backend/src/main/resources/mcp/generation.sql) を専用 DB に一度適用する。既存の行は生成不可のまま。実行ロールには公開許可の更新権限を渡さない。
2. 管理者が出力先、テンプレート、既定値、処理量をレビューし、承認した版ディレクトリに対して `python3 -I tools/promarker-workspace/workspace.py digest "$source"` を実行する。設定ファイルだけでなく隠しファイルを含む全体の SHA-256 を使う。
3. psql で確認済みの変数を使って下の SQL を実行し、対象が 1 行であることを確認する。許可を外すには revision_sha256 を NULL に戻す。
4. MIREL_MCP_GENERATION=true を設定して再起動する。クライアントから promarker:generate を単独で要求し、利用者が生成と ZIP 取得に同意する。この権限には読み取り操作も含まれる。端末に書き込む権限は含まれない。

```sql
update mirel_mcp.mcp_publication set revision_sha256 = :'digest'
where tenant_id = :'tenant' and subject_id = :'subject' and client_id = :'client'
  and stencil_id = :'id' and serial = :'serial' and settings_sha256 = :'settings_digest';
```

## 従来版の JSON 契約

CLI は標準入力から JSON オブジェクトを 1 件受け取る。成功時の data は MCP の structuredContent に対応する。生成時だけ CLI が archiveBase64 を検査・保存し、ローカルの archive パスに置き換える。

| CLI | MCP ツール | 入力 | 結果 |
| --- | --- | --- | --- |
| search | promarker_search | 任意の query | stencils に id、name、serial |
| describe | promarker_describe | id、serial | id、serial、inputs の定義 |
| validate | promarker_validate | id、serial、任意の inputs | id、serial、valid。生成は行わない |
| generate | promarker_generate | validate と同じ | id、serial、stencilSha256、archiveSha256、files、archiveBase64 |

成功時は version=1、ok=true、exitCode=0 と data、失敗時は ok=false と error を返す。終了コードは 1 が業務エラー、2 が設定・JSON、3 が HTTP 401・403、4 が通信・応答・ZIP 検査、5 が保存失敗。入力検査失敗は invalid_inputs、非対応項目は unsupported_inputs。MCP ではツールエラーまたは不正な引数の JSON-RPC エラーを返す。

## 実行例

MIREL_MCP_URL は HTTPS の /mcp まで指定する。MIREL_MCP_TOKEN には発行済みの Bearer の値だけを秘密管理経由で渡す。CLI 自身にログイン機能はない。以下は Bash で Python Domain Boundary の版を公開済みの場合の例。

```bash
set -eu
export PROMARKER_OUTPUT="$(mktemp -d)"
source=backend/src/main/resources/promarker/stencil/samples/samples/python-boundary/261218A
cli=(python3 -I tools/mcp/mirel.py)
echo '{"query":"boundary"}' | "${cli[@]}" search
echo '{"id":"/samples/python-boundary","serial":"261218A"}' | "${cli[@]}" describe
request='{"id":"/samples/python-boundary","serial":"261218A","inputs":{"forbidden":"sqlite3"}}'
echo "$request" | "${cli[@]}" validate
echo "$request" | "${cli[@]}" generate > "$PROMARKER_OUTPUT/result.json"
echo '{"forbidden":"sqlite3"}' > "$PROMARKER_OUTPUT/inputs.json"
result_field() { python3 -c 'import json,sys; print(json.load(sys.stdin)["data"][sys.argv[1]])' "$1" < "$PROMARKER_OUTPUT/result.json"; }
mkdir "$PROMARKER_OUTPUT/target"
args=("$(result_field archive)" --id /samples/python-boundary --serial 261218A
      --source "$source" --digest "$(result_field stencilSha256)"
      --inputs "$PROMARKER_OUTPUT/inputs.json" --root "$PROMARKER_OUTPUT/target")
python3 -I tools/promarker-workspace/workspace.py plan "${args[@]}"
```

差分と対象パスを確認する。適用を承認したときだけ、同じシェルで次の操作を行う。競合や承認後の変更があれば停止する。既存ファイルは上書きしない。

```bash
read -r -p '承認した plan_sha256 > ' approval
python3 -I tools/promarker-workspace/workspace.py apply "${args[@]}" --approve "$approval"
python3 -I tools/promarker-workspace/workspace.py verify "${args[@]}"
```

## 対応範囲

- 自己完結した UTF-8 の FreeMarker テンプレートを対象とする。親設定、旧形式の独自バインド、Excel ファイル、パスワード項目は対象外。入力は宣言済みの文字列・数値・真偽値で最大 100 項目。文字列は 4096 文字、HTTP 本文は 64 KiB まで。
- 版全体は 128 ファイル・合計 1 MiB、出力も圧縮前合計 1 MiB まで。サーバーはメモリ上で承認したバイト列から ZIP を作り、保存しない。テンプレートは信頼できる管理者が承認したものに限定する。CPU 時間を隔離する実行環境は含まない。
- [結合試験](../../tools/mcp/check_generation.py) は McpBrowserTest から MCP_TEST_PYTHON を指定して実行する。ローカル HTTPS の同意画面、Python SDK、CLI、[差分・適用ツール](../../tools/promarker-workspace/README.md) を通す。承認値を自動で渡す試験は一時ディレクトリだけで行う。
