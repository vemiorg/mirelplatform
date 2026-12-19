# 読取 API の応答から画面までの契約

[工程3の判断表](../../inventory-rules.html#review)　／　[保留と判断者](../../rules/review.md)　／　[Studio の課題](https://nyask.vemi.jp/items/01a28c5b-63a6-7e19-bc35-e6646a1cc1e1)

固定版 1fe6d788 で実行した隔離試験。3操作で共通判定を試作した。利用側に生成するファイルは0件。組織標準としての採択は未承認。

## 試作で共有する部分

- **R01・N01**　単発 GET の JSON 応答だけを受け取る。Service と実行文脈を代替して実際の Controller を MockMvc で呼び、応答本文を一時ディレクトリに保存する。認証フィルター、実 DB、実ユーザーの情報は使わない。
- **F02・R02**　通信部分を代替し、実際のクライアントと画面コンポーネントに応答を渡す。共通の判定は必須パスをたどり、各階層にキーがあることと値の型を検査する。欠落、null、誤った階層、型違いを拒否する。配列の長さ、要素の識別子、画面上の値は操作別に照合する。
- **T01**　実行件数と代表ケース名を機械的に照合する。既知の不一致を検出して成功した試験は、変更後の受入試験にそのまま使わない。修正時は両画面の期待値を成功側へ切り替える。

| 操作 | 実際の経路 | 合成入力と期待値 |
|---|---|---|
| 未読件数 | AnnouncementController → Axios の通信代役 → getUnreadCount → NotificationPopover | count は 0、1、99、100。表示は非表示、1、99、99+。未認証は 401、Service 呼出しなし |
| モデル詳細 | ModelController → fetch の通信代役 → listModel → DataBrowserPage・RecordGrid と EntityEditPage | 項目0件は空表示。1件は列 recordData.itemId、編集欄 itemId。API の必須項目がない場合は不合格 |
| モデル一覧 | ModelController.search → fetch の通信代役 → listModels → DataBrowserPage・ModelSelector | 0・1・2件。ID が選択肢の値、名前が表示名になる。2件は Sample、Alpha の順を保つ |

## 観測と比較

現行の Studio は data.fields を返し、両画面は data.modelers を参照する。0件と1件の両方で、データブラウザの filter と編集画面の length が例外になった。配列名だけを合わせた試験では空配列の表示が成功し、1件では列が recordData.undefined、編集欄は空。さらに pk.fieldId と pk.modelId を各要素の直下へ対応させた比較実験で、両画面の期待値を得た。比較実験での変換は試験内のみ。保存時の逆変換、旧クライアントへの影響、実データでの描画、権限は未検証。

表示の検証は jsdom。通知の反映、実際のモデル選択、列の組み立て、編集行の表示を対象とする。周囲のレイアウトや共通 UI 部品は代役。表の仮想スクロールやキーボード操作、バックエンドとの実通信を含む E2E は含めない。

### 一覧の変換で失われる情報

[一覧の取得](../../../backend/src/main/java/jp/vemi/mirel/apps/studio/application/controller/ModelController.java) で Service だけを置き換え、JSON を実際の [listModels](../../../apps/frontend-v3/src/features/studio/modeler/api/modelerApi.ts) に渡した。[DataBrowserPage](../../../apps/frontend-v3/src/features/studio/data/pages/DataBrowserPage.tsx) から [ModelSelector](../../../apps/frontend-v3/src/features/studio/modeler/components/ModelSelector.tsx) に渡る値と表示名を、先頭の未選択行を除いて照合した。空の data、1件、2件は期待どおり。空のモデル名を許すか、検索や並び順の業務仕様が正しいかは決めていない。

- data を省略するか null にすると、利用側の既定値で 0 件になる。変換前に必須性と型を検査して両方を拒否した。合成した不正応答で、実環境で発生した記録はない。
- 2件目だけの ID 欠落、型違い、行欠落、表示名の取り違え、行の交換を検出した。隔離コピーで2件目の表示名を1件目と同じに変更した追加試験では、0件と1件は合格、2件だけが不合格。製品ファイルの変更は残していない。

## 何が入力だけで変わるか

[操作台帳](operations.json) は合成データを記述する試験用の JSON。操作の主キーは id。columns の operation で項目行を引き、件数を照合する。未登録・重複・未知の型・参照切れは拒否。配列内の対応行は台帳順、応答は受信順で比較する。各プロジェクトの Excel や製品 MCP に読み込ませる仕様は含めない。

| 担当 | 今回の変更 | 所有者 |
|---|---|---|
| 既存の判定 | 必須パスと integer・array・text の型判定を工程3からそのまま移動 | 試験共通部の担当 |
| 新しい共通処理 | [操作の選択と比較](read-contract.ts) で要求先を照合し、配列の各行から変換前後の値を取り出す。列の対応と順序が変われば失敗 | 試験共通部の担当 |
| 操作別の入力 | 一覧に操作1行と項目対応2行を追加。modelId → value、modelName → text。別名の操作をデータだけで追加する合成試験でも判定処理の分岐は不要 | API と画面の担当 |
| 手書きの準備 | 検索結果を用意する Service の代役、通信の代役と選択肢の表示確認。操作 ID、入力と出力のパスを指定するだけでは準備できない | 機能の試験担当 |

## 再現

Java 21、Node.js 24、Python 3、Gradle ラッパーと、同一 lockfile で依存を準備済みの mirelplatform が必要。開発作業先に依存がある場合はリポジトリのルートで次を実行する。別の作業先の依存を使う場合は環境変数 PROMARKER_DEPS_ROOT にそのルートの絶対パスを指定する。

```sh
bash .promarker/patterns/read-contract/verify.sh
```

[実行スクリプト](verify.sh) は指定版を一時展開し、[提供側の試験](ReviewEnvelopeTest.java) と [利用側の試験](contract.review.test.tsx) を一時展開先にのみ追加する。MockMvc 10件と Vitest 45件、合計55件成功。工程3の7件と25件を含む。追加分は一覧の提供側3件、利用側の表示・変換・要求先12件、台帳と共通判定の検証8件。既知の詳細画面の不一致を捕捉する試験も含む。

## 工程5の判断

現状は共通関数とデータを試験内で利用できるため、操作別の生成は見送る。既存の Controller・Service・クライアント・画面・手書き試験は参照先であり、上書きしない。検証用の一時展開先でも同名の資産があれば停止する。今後別の機能へ導入して、共通の初期化コードに繰り返しが残ることを確認できたら、試験担当者が新規ファイルの初回作成だけを再検討する。
