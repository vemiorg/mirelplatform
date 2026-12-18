# ProMarker MCP の構造化パラメータ案

MIREL#3572 の設計と [独立した契約試験](../../tools/promarker-contract/README.md)。ここで提案する入れ子の入力、アップロード、版固定は製品に未導入。[現行の CLI と共通 MCP](04_CLI_MCP.md) では inputs の各値は単純値に限られる。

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

- ステンシル作者が [入力スキーマ](../../tools/promarker-contract/table/schema.json) と [関係の規則](../../tools/promarker-contract/table/stencil-settings.yml) を版に同梱する。表は行オブジェクトの順序付き配列。ルートは名前付きの入力。単純値とオブジェクト、配列を混在させる。既定値は未指定のときだけ適用し、null、空文字、false、0、文字列 "01" を区別する。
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

1. 利用者が Web のファイル選択または CLI のローカル引数で対象を明示する。CLI は作業ツリー上の実体を使い、ルート外やシンボリックリンク、Git LFS のポインタだけの状態を拒否する。未コミットの編集があれば明示する。コミット ID は出所の補足に使い、送るバイト列の SHA-256 を正とする。
2. 信頼されたクライアントが選択したファイルを一度読み、同じバイト列を専用の認可済み HTTP アップロード先へ送る。例は POST /apps/mste/api/structured/uploads、本文は xlsx、X-Content-SHA256 にハッシュ。再保存、シートの切り出し、JSON 変換は不要。MCP に絶対パスや Base64 を渡さない。サーバーが任意のリポジトリを取得する処理も不要。
3. サーバーは内容と上限を検査し、不透明な uploadId、照合した sha256、期限を返す。テナント、主体、クライアント、目的、承認した版に束縛する。一般の fileId を流用しない。新規の外部送信なので、送信対象が選択したブック全体に及ぶことをクライアントで表示する。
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

5. 公開した対応付けを使って同じ入力モデルに解決する。ファイルに専用の対応表を追記しなくても使えるよう、シート・列・開始行はステンシル側でも宣言可能にする。既存の _@generate を使う場合も承認した対応付けを確認する。任意のレイアウトを自動推定しない。認可された利用者には診断に元のセル（例 Definitions!D5）も付ける。
6. 同じ uploadId を validate、preview、generate で再利用する。プレビュー後にブックを編集した場合は再アップロードしてやり直す。失効、削除、別主体、内容の不一致は拒否。処理終了または期限切れで原本と派生データを破棄する。

### 管理済みの全体台帳を引用する場合

uploadId と sha256 の代わりに source と revision の組を指定する案。台帳全体を版ごとに一度読み、同一シートから複数の論理表を得る既存の仕組みも利用できる。用途・ID などの宣言したキーから対象と関連行を選択し、許可列を投影する。元の行順とセル位置を保持する。複数部品は同じ不変の選択結果を共有する。利用者に見せられない行の存在や件数は診断にも出さない。

両経路で入力名ごとの供給元を一つに限定する。直接入力との競合、参照とアップロードの混在、未宣言の選択条件は拒否。入力元によらず同じ検証器と描画器を通す。由来や権限を示す値はテンプレートに含めない。

## 導入と受入条件

1. **直接入力を先行。** 共通 McpGateway のツール記述と実行時検査を対象ツールだけ拡張し、PublishedStencils が承認済み版を確認する。既存の単純入力、Web の file、無関係な MCP ツールは従来どおり。旧版への入れ子や file、password、型なしを共通 MCP で解禁しない。既存の HTTP 本文上限 65,536 B を維持する。
2. **版固定・診断を共用。** MIREL#3569 と既存の終了コードおよび許可条件を合わせる。実 SDK・CLI で入力修正からプレビュー・生成までを試験。pin は設定、スキーマ、変換器、全テンプレートの版を固定。previewToken は主体、入力元と世代、選択条件、型付き入力、出力一覧を束縛し、再認可後に照合する。失敗時は部分配布しない。
3. **アップロードを個別に有効化。** 原本と受信バイトの一致、直接入力との型・行順・生成結果の一致、参照エラーの元セル、期限、他テナント・他利用者、ハッシュ変更を確認する。圧縮前後の容量、総セル、深さ、処理時間を制限し、式、外部リンク、マクロを拒否する。監査に原本、パス、入力値、トークンを残さない。
4. **管理済み参照は独立して導入。** 行・列の公開、版切替、失効、選択の再利用を試験する。問題があれば該当入力元の公開許可を外し、未使用の参照・プレビューを失効させる。直接入力は単独で利用できるようにする。
