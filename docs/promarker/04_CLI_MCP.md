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
| describe | promarker_describe | id、serial | id、serial、inputs の定義、generationAllowed |
| validate | promarker_validate | id、serial、任意の inputs | id、serial、valid。生成は行わない |
| preview | promarker_preview | validate と同じ | id、serial、stencilSha256、files（パスとSHA-256） |
| generate | promarker_generate | validate と同じ | id、serial、stencilSha256、archiveSha256、files、archiveBase64 |

成功時は version=1、ok=true、exitCode=0 と data、失敗時は ok=false と error を返す。終了コードは 1 が業務エラー、2 が設定・JSON、3 が HTTP 401・403、4 が通信・応答・ZIP 検査、5 が保存失敗。入力検査失敗は invalid_inputs、非対応項目は unsupported_inputs。MCP ではツールエラーまたは不正な引数の JSON-RPC エラーを返す。

### 入力の確認と修正

`describe` の `generationAllowed` は、現在の利用者・テナント・クライアントに対するその版の生成許可と入力形式の対応状況を表す。ファイルの変更や実行時の失敗までは予測しない。プレビューと生成では毎回、権限と承認時の版全体のハッシュを再検査する。どちらも `promarker:generate` が必要。プレビューでは同じテンプレートをメモリ上で処理し、ZIP と本文を返さない。

- `readOnly` は参照由来の項目、`supported` は MCP での入力可否を示す。編集可能な対応項目には `hasDefault` と `validation.required` が付く。必須でも既定値があれば省略時に適用される。空文字を送ると既定値は使われない。
- 文字列は `minLength` と `maxLength`、数値は `minimum` と `maximum` を返す。既存の設定にある数値項目の minLength と maxLength は数値の範囲として扱う。
- 項目に `mcpPublicConstraints: true` を指定して公開を承認した場合のみ、`validation.pattern`（Java の正規表現を find で判定）と `options`（選択可能な値の文字列配列）を返す。既定値、選択肢のラベル、独自エラー文は返さない。設定変更時はハッシュの再承認が必要。
- 入力エラーは従来の `error` に加え `errors` に理由を返す。例えば `{"field":"forbidden","code":"PATTERN_MISMATCH"}`。他に REQUIRED、TYPE_MISMATCH、TOO_SHORT、TOO_LONG、BELOW_MINIMUM、ABOVE_MAXIMUM、INVALID_OPTION、READ_ONLY、UNSUPPORTED_TYPE がある。UNKNOWN_FIELD は未宣言のキーを反射しないため field を含まない。

### リポジトリのプロファイルを使う

[設定例](../../.promarker/project.json) は公開可能な既定入力、ID、版、版全体の SHA-256 を固定する。接続先と資格情報は含めない。リポジトリ直下で明示的に `--profile 名前` を指定したときだけ読み込む。入力 JSON では inputs だけを上書きできる。describe は空オブジェクトを受け取る。preview と generate の応答が固定した版に一致しない場合は終了コード 4 で停止し、ZIP を保存しない。設定だけでは公開権限は付与されない。

以下は同梱の Python Domain Boundary を公開済みの環境で実行する。このプロファイルでは `tools/mcp/domain/` から HTTP クライアント `httpx` への直接依存を禁止する。通信処理は CLI に分離する。生成された AGENTS.md や CI はこのリポジトリ直下に適用しない。

```bash
set -eu
export PROMARKER_OUTPUT="$(mktemp -d)"
for op in describe validate preview generate; do
  echo '{}' | python3 -I tools/mcp/mirel.py "$op" --profile boundary-check
done
```

[共通の利用手順](../../.agents/skills/promarker/SKILL.md) と [実際の結合試験](../../tools/mcp/check_generation.py) を参照。試験では使い捨ての利用者だけに対象版を公開し、誤入力、再検証、4ファイルの照合、差分承認と適用、依存違反の検出と修正を確認する。生成した検査スクリプトで実際の `tools/mcp/domain/` を読み取り、違反の注入と修正だけを一時コピーで行う。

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

## 適用履歴から配布版の状態を調べる

適用先を作業ディレクトリとし、workspace.py が返した receipt を指定する。ファイル本文、ローカルパス、入力値は送信しない。MCP への認証と promarker:read が必要。下記の MIREL_CLI は信頼した mirel.py の絶対パスを指定する。

```sh
python3 -I "$MIREL_CLI" revision_status --receipt "$RECEIPT"
```

現在の配布先で公開中なら current、別の版に切り替わった場合は superseded、関係する全配布先で廃止済みなら retired。activeSerials に複数の公開版があっても自動選択しない。カタログ未対応、履歴のない個別公開、権限喪失、指紋違い、通信失敗などは判定不能。エラーや検索結果の不在は廃止を意味しない。照会によってファイルの削除、更新、プロファイルの変更は行われない。
