# ProMarker MCP の構造化パラメータ

[共通 MCP](04_CLI_MCP.md) のオプション。既定では無効。ステンシルが公開する型に従って、直接入力、手元の Excel、管理済みの版を組み合わせられる。一般の file 入力は引き続き MCP の対象外。

## 有効化と公開

1. 共通 MCP の設定に `MIREL_MCP_STRUCTURED=true` を追加して再起動する。読み取りには promarker:read、プレビューと生成には既存の generation.sql、MIREL_MCP_GENERATION、promarker:generate の許可も必要。構造化版を旧版の Web 生成に流すことはできない。
2. [テーブル](../../tools/promarker-contract/table/) または [メニュー](../../tools/promarker-contract/menu/) のディレクトリ一式を、ステンシルのルート下でそれぞれ example/table/261219C または example/menu/261219C に配置する。これはサンプルであり、自動公開はされない。input.json は利用例。描画対象は files/ 内だけにする。
3. 公開する schema.json のバイト列の SHA-256 を stencil-settings.yml の inputContract.schemaSha256 に記載する。スキーマと rules は describe で見える。秘密の定数、既定値、機密パターンを含めない。正規表現やテンプレートの計算量、出力先を審査する。旧 dataElement は混在させない。
4. 公開行には設定ファイルの SHA-256 を settings_sha256 として登録し、生成を許可する場合は版全体の指紋を revision_sha256 に登録する。配置した版のディレクトリを対象に `python3 -I tools/promarker-workspace/workspace.py digest "$source"` で指紋を計算する。対象のテナント・利用者・クライアントにだけ許可する。契約変更時は新しい serial で公開する。
5. 一時アップロードの解析結果とプレビューはノード内の容量制限付きキャッシュに保持する。複数ノード運用では同じノードへルーティングする。再起動・容量超過・期限切れ時は再アップロードまたは再プレビューが必要。

## 基本の呼び方

ステンシルごとに異なる構造を、同じツールの inputs に渡す。事前の台帳登録やファイルは不要。例えばテーブル定義を指定する場合、promarker_validate の arguments は次の形になる。pin は describe で取得した版の固定値に置き換える。

```json
{
  "id": "/example/table",
  "serial": "261219C",
  "pin": "<describe の結果>",
  "inputs": {
    "module": "sales",
    "table": {
      "name": "product",
      "columns": [
        {"name": "code", "type": "string", "length": 12, "nullable": false},
        {"name": "price", "type": "integer", "nullable": true}
      ]
    },
    "indexes": [{"name": "by_code", "keys": ["code"]}],
    "options": {"audit": false, "tags": ["01", "02"], "note": null}
  }
}
```

別のステンシルでは [画面メニュー](../../tools/promarker-contract/menu/input.json) のように、sections の各要素に actions の配列を持てる。業務ごとのツール追加も、構造データの文字列化も不要。テンプレートは table.columns や sections を直接反復できる。

| 操作 | 引数 | 結果 |
|---|---|---|
| promarker_describe | id、serial | 版を固定する pin、schemaVersion、解決後の inputs 全体の inputSchema、一意・参照規則、許可した入力元 |
| promarker_validate | id、serial、pin、inputs、任意の bindings | valid または公開可能な diagnostics。描画しない |
| promarker_preview | validate と同じ | 生成予定のパス・SHA-256、短命の previewToken。生成権限が必要 |
| promarker_generate | 同じ引数に previewToken を追加 | プレビューとの一致を確認した生成結果。既存の ZIP 検査・ローカル適用手順を維持 |

## 入力を管理する単位

- ステンシル作者が [入力スキーマ](../../tools/promarker-contract/table/schema.json) と [関係の規則](../../tools/promarker-contract/table/stencil-settings.yml) を版に同梱する。表は行オブジェクトの順序付き配列。ルートは名前付きの入力。単純値とオブジェクト、配列を混在させる。未指定、null、空文字、false、0、文字列 "01" を検証で区別する。自動の既定値補完は行わない。FreeMarker では null と未指定が同様に扱われる。
- tools/list は固定の外枠を説明する。版の選択後に describe が開示できる型・説明・制約を返す。入力の作成・修正中はクライアントが値を保持する。別版で再利用するときは新しい契約で検査し直す。
- 公開時にスキーマ、識別子、変換定義、衝突、参照先、型の整合と計算量を検査する。外部のスキーマや利用者が指定した式は評価しない。規則内の * は配列走査を示す。診断は具体的な添字を使用する。
- サーバーは JSON の重複キーを Map 化する前に拒否。解決後の値に型、必須、未知項目、範囲、配列の一意性、参照整合性を順に適用する。例では索引の keys が table.columns の name を参照する。構造をファイル名に暗黙変換しない。

2列目の nullable に文字列 "false" を送った場合の structuredContent を示す。pointer は inputs を根とする JSON Pointer。値、未知の入力名、内部の例外は返さない。

```json
{"valid":false,"error":"invalid_inputs","diagnostics":[
  {"pointer":"/table/columns/1/nullable","code":"type"}
]}
```

## 任意の入力元

| 用意できるもの | 利用方法 |
|---|---|
| 対話で作った値、JSON、他ツールの結果 | inputs に直接渡す |
| リポジトリで管理している Excel | チェックアウト済みの .xlsx をそのまま一時アップロードする。台帳サービスへの事前登録は不要 |
| 管理済みの定義書や台帳サービス | 公開済みの論理データ版を参照する。既に登録されている原本の再送は不要 |

### リポジトリの Excel をそのまま使う

1. Web API の呼び出し元または CLI のローカル引数で対象を明示する。CLI は作業ツリー上の実体を使い、作業ディレクトリの外やシンボリックリンク、Git LFS のポインタだけの状態を拒否する。未コミットの編集があれば明示する。送るバイト列の SHA-256 を正とする。
2. 信頼されたクライアントが選択したファイルを一度読み、同じバイト列を専用の認可済み HTTP アップロード先へ送る。例は コンテキストパス配下の POST /apps/mste/api/structured/uploads、本文は xlsx、X-Content-SHA256 にハッシュ。再保存、シートの切り出し、JSON 変換は不要。MCP に絶対パスや Base64 を渡さない。サーバーが任意のリポジトリを取得する処理も不要。
3. サーバーは内容と上限を検査し、不透明な uploadId、照合した sha256、期限を返す。テナント、主体、クライアント、目的、承認した版に束縛する。一般の fileId を流用しない。**ブック全体を送信する。** 入力値にしないシートも含むため送信先を確認する。
4. 対象の入力を bindings で指定する。次の例は同じ id、serial、pin に渡す部分。mapping は版に登録した対応付け。table と indexes は Excel から取得し、module と options は直接指定する。

```json
{
  "inputs": {"module":"sales","options":{"audit":false,"tags":["01","02"],"note":null}},
  "bindings": [{
    "mapping":"table-and-indexes-v1",
    "selector":{"tableId":"product"},
    "uploadId":"<一時アップロードの結果>",
    "sha256":"<受信したファイルの SHA-256>"
  }]
}
```

5. 公開した対応付けを使って同じ入力モデルに解決する。ファイルに専用の対応表を追記しなくても使えるよう、シート・列・開始行はステンシル側でも宣言可能にする。旧 _@generate のあるブックも、新経路では版側の宣言だけを使用する。任意のレイアウトを自動推定しない。認可された利用者には診断に元のセル（例 Definitions!D5）も付ける。
6. 同じ uploadId を validate、preview、generate で再利用する。プレビュー後にブックを編集した場合は再アップロードしてやり直す。原本は解析後に保持しない。キャッシュの有効期間は最長10分。別主体やハッシュ違いでは参照できない。

### 管理済みの全体台帳を引用する場合

管理者が専用 MCP DB に [workbooks.sql](../../backend/src/main/resources/mcp/workbooks.sql) を適用し、実行ロールに SELECT のみを許可する。mcp_workbook に公開行の所有者・版・settings_sha256、mapping_id、source_id、revision、selector_json、期限、原本バイトと原本 SHA-256 を登録する。selector_json は名前順・空白なしの JSON 文字列。例は `{"tableId":"product"}`。同じ版を上書きせず新しい revision を採番する。

bindings の uploadId を外し、source、revision を指定する。sha256 は承認した原本のものを残す。構造化入力は bindings を省略するか、1件だけ指定する。同じ入力を直接指定して上書きすることはできない。管理済みの選択では実行ごとに権限と期限を照合し、物理セルを開示しない。

```json
{"mapping":"table-and-indexes-v1","selector":{"tableId":"product"},
 "source":"project-tables","revision":"R7","sha256":"<原本の SHA-256>"}
```

### シートと出力の対応付け

[設定例](../../tools/promarker-contract/table/stencil-settings.yml) の mappings は名前ごとに upload / managed の許可、selector の必須キー、outputs を宣言する。Definitions シートは1行目が見出し、2行目以降が A から順にテーブル名・列名・型・null 可否・長さ・単一列索引名。D は Excel の真偽値、E は数値、他は文字列。対象テーブルの F が空の行は索引を作らない。

- path はトップレベルの入力名または `table.columns` のように1段下の項目。from は selector の文字列を値にする。
- 表には sheet、開始行 start、任意の終了行 end（いずれも1始まりで両端を含む）、列を指定する。where のキーは Excel 列、値は selector の項目名。先に定義した表の列を `$fields.group` のように指定すれば関連行だけを抽出する。present はその列が空の行を除く。required が false なら0行を許す。
- columns は出力フィールド名から列記号への対応。列記号の配列を指定すると値も配列になる。同じシートに複数表を置ける。行順を維持し、選択結果は各出力テンプレートで共有する。

## CLI で再現する

Python 3.13 と [CLI の依存関係](../../tools/mcp/requirements.txt) および jq を使用する。接続環境変数は [共通 MCP](04_CLI_MCP.md) と同じ。以下は Bash でリポジトリのルートから実行する。例の入力値には機密情報を含めない。

```bash
set -euo pipefail
cli=(python3 -I tools/mcp/mirel.py)
sample=tools/promarker-contract/table/input.json
export PROMARKER_OUTPUT="$(mktemp -d)"
desc=$(jq '{id,serial}' "$sample" | "${cli[@]}" describe)
request=$(jq --arg pin "$(jq -r .data.pin <<<"$desc")" '. + {pin:$pin}' "$sample")
"${cli[@]}" validate <<<"$request"
```

直接入力だけで進む場合は次のブロックを飛ばす。Excel を使う場合は対象を実際の相対パスに置き換える。

```bash
mapping=table-and-indexes-v1
receipt=$(jq --arg mapping "$mapping" '{id,serial,pin,mapping:$mapping}' <<<"$request" |
  "${cli[@]}" upload definitions.xlsx)
request=$(jq --arg mapping "$mapping" --argjson receipt "$receipt" '
  del(.inputs.table, .inputs.indexes) |
  .bindings=[{mapping:$mapping,selector:{tableId:"product"},
              uploadId:$receipt.data.uploadId,sha256:$receipt.data.sha256}]' <<<"$request")
"${cli[@]}" validate <<<"$request"
```

プレビューの files を確認後、同じ要求に previewToken を付ける。CLI はさらに previewFiles と ZIP の一致を確認する。previewFiles は CLI 専用で、MCP には送信しない。

```bash
preview=$("${cli[@]}" preview <<<"$request")
jq .data.files <<<"$preview"
jq --argjson p "$preview" '. + {previewToken:$p.data.previewToken,previewFiles:$p.data.files}' \
  <<<"$request" | "${cli[@]}" generate
```

## Web API と運用上の制限

- 接続先の /mcp を次のパスに置き換え、コンテキストパスは維持する。POST `/apps/mste/api/structured/{describe,validate,preview,generate}` は共通 MCP と同じ Bearer、権限、監査を使用する。既存 Web セッションの Cookie だけでは呼べない。引数を content に入れ、id を stencilCanonicalName、serial を serialNo とする。成功時は data と空の errors、入力エラーは HTTP 422 と data.diagnostics を返す。生成時は ZIP の archiveBase64 を含む。既存フォームの変更はない。
- uploads は同じ接頭辞に POST。Content-Type は application/vnd.openxmlformats-officedocument.spreadsheetml.sheet。X-ProMarker-Input は id、serial、pin、mapping の JSON を Base64url 化した値。X-Content-SHA256 は原本の小文字16進ハッシュ。成功時は 201 と uploadId、sha256、expiresIn を返す。
- MCP と Web の JSON 本文は固定長 65,536 バイト以下。構造の深さ8、各配列2,000件、文字列4,096コードポイントまで。スキーマは 2020-12 の閉じた object、array、基本型、範囲、pattern、enum、const、allOf、if/then/else、not 等に限定する。外部参照や default は不可。
- Excel は xlsx 8 MiB、展開後64 MiB、256エントリー、32シート、物理行番号50,000、128列、総セルと読取対象各50万以内。式、外部リンク、マクロ、エラーセルを拒否する。日付や先頭ゼロのあるコードは文字列にする。巨大な台帳の性能は導入先で評価する。
- pin は設定、スキーマ、テンプレートを含む版全体の指紋。生成では公開行の revision_sha256 とも照合する。プレビューの有効期間は最長5分。主体、版、入力値、入力元、選択条件、出力一覧が一致した場合だけ1回使える。旧版の generate には新しい引数は不要。
- 無効化するには対象の公開行・管理済み版を撤回するか MIREL_MCP_STRUCTURED を無効にして再起動する。通常の file、password、未宣言型は共通 MCP で利用できない。

[Python の単体試験](../../tools/promarker-contract/README.md) ・ [HTTP 結合試験](../../backend/src/test/java/jp/vemi/mirel/foundation/mcp/StructuredHttpTest.java)
