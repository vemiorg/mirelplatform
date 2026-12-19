# 2　開発ルール候補

[全体地図](inventory.md)　｜　[既存機能の照合](examples.md)

**判定の意味**　「明文」は既存ガイド上の指示、「設定」はビルド・構成ファイルが決める事実、「観察」は調査版の実例、「提案」はレビュー前の判断。明文と設定が食い違う箇所は両方を示す。現在動くものを調べるときは設定と呼び出し元を確認し、今後の標準にするかは別に決める。

## 適用範囲の再評価

[比較結果](../inventory-rules.html#comparisons) と [適用判断](review.md) を対応づけた。対象は 1fe6d788。以下の判定は未承認。

- **命名と配置**　ガイドの配置・応答形式はアプリ横断の不変条件にはできない。Controller 末尾の40件中、REST は38件、画面用が2件。REST のうち23件は application/controller 階層の外。さらに逐次受信があるため、操作の返却形式まで特定する（N01）。
- **依存方向**　foundation 内のアプリの明示 import は MCP の登録箇所に1件。後続版 427b6572 では HTTP 受付を加えて2件。登録が必要な場合でもアプリの処理を基盤へ複製しない（D01）。
- **試験**　既存テストの配置と実行の有無を区別する。依存の数では実物・モックの組み合わせや終了処理を決められない（T01・T02）。[実行条件と結果](../patterns/service-read/README.md#追加比較) を参照。

## 共通にできること

| ID・範囲 | 根拠と判断 | 変更時の確認 |
|---|---|---|
| R01　全体 | **明文**　[全体ガイド §1](../../.github/copilot-instructions.md) は対象ドメインの明示を求める。**提案**　アプリ固有、共通基盤、共通UI、クライアント、生成エンジンのどこを変更するか記録する。 | 対象パスと依存する既存型、変更しない領域を並べる。未関係な層は生成対象から落とす。 |
| R02　互換性 | **観察**　[機能の照合](examples.md) の通りURL・入力・応答・例外処理は機能で異なる。**提案**　同じAPI群のサーバーと利用側の契約を対で扱う。 | メソッド、パス、入力の包み方、欠落値、状態コード、レスポンス型とエラーを試験。互換性を変える場合は移行の判断を別に残す。 |
| R03　認証・認可 | **設定**　[WebSecurityConfig](../../backend/src/main/java/jp/vemi/mirel/WebSecurityConfig.java) は経路と有効設定で挙動が変わる。**提案**　匿名許可や管理権限をテンプレートで自動追加しない。 | [セキュリティガイド](../../.github/copilot/security.md) と既存のFilter・メソッド認可を照合。未認証、権限不足、許可時を分ける。管理用のURLだけで保護を判断しない。 |
| R04　テナント | **観察**　[ExecutionContextFilter](../../backend/src/main/java/jp/vemi/mirel/foundation/context/ExecutionContextFilter.java) が文脈を解決し、[ExecutionContext](../../backend/src/main/java/jp/vemi/mirel/foundation/context/ExecutionContext.java) が利用者等を提供する。**提案**　対象選択とアクセス許可を分ける。 | 対象が全体共通、テナント単位、個人単位、配信先指定のどれかを先に確認。別テナント、別利用者、文脈欠落の試験を該当範囲で用意。どのテーブルにも一律に tenant_id を足さない。 |
| R05　変更とテスト | **提案**　1つの生成先には1つの書き手を割り当てる。手書きの実装は依存先として扱い、同名だけで互換と見なさない。 | [適用ツールの制約](../../tools/promarker-workspace/README.md) に従い、同一内容・新規・差分・対象外を区別。既存ファイルの編集は別途レビュー。正常系と代表的な失敗系を準備。 |

## サーバーで判断を分けること

### B01　配置と呼び出し契約

**明文**　[Backendガイド §実装ポリシー](../../.github/copilot/backend.md) には domain/dto、application/controller/request、ApiRequest.model、ApiResponse、@Operation、mste のパスが挙がる。

**観察**　mste ではドメインAPIが内部の ApiRequest を組み立てる。HTTPの body がそのまま model になるとは限らない。お知らせは dto と controller がアプリ直下。Studioには application/api と modeler の下位構造もある。Miraにはイベントストリームがある。

**提案**　新規APIは既存の近い契約を調べ、リクエスト型、応答型、例外の変換、OpenAPI記述をセットでレビューする。mste固有の配置・パスやJSONラッパーの全体適用は保留。共通例外の対象は [GlobalExceptionHandler](../../backend/src/main/java/jp/vemi/mirel/foundation/web/exception/GlobalExceptionHandler.java) と各メソッドの明示的な応答を照合する。

### B02　Service・Repository・トランザクション

**観察**　mste と selenade には Service と ServiceImp の組がある。announcement と studio には直接注入される具象Serviceがある。宣言されている Service 数、Controller 数から対応関係は推定できない。

**提案**　まず既存契約で足りるか確認する。追加が必要な場合は、呼び出し側、業務判断、データ取得の責務、更新のまとまり、戻り値と失敗時の扱いを決める。インターフェース、実装、Repositoryの自動同時生成は保留。読取専用やロールバックの境界を決め、複数の取得先がある場合は部分欠落・取得失敗・整合性も確認する。

**明文と例外**　[Gradle](../../backend/build.gradle) にSpring Data JPAがあり、既存のアプリに利用例がある。一方で [MCPの永続化](../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpJdbcGrants.java) も存在する。既存のアクセス方式とDB変更手順を確認し、DDLや移行スクリプトを自動適用しない。[db/migration](../../backend/src/main/resources/db/migration/) の存在だけでは移行ツールの自動実行は保証されない。

### B03　拡張性

**提案**　値が固定の局所ルールはクラス内の非公開 Constants でまとめる選択肢を持つ。共有定義が既にあれば参照する。環境や利用者ごとに変わる値は設定や注入する依存で扱う。空の定数クラスや将来用途が未定の抽象層は作らない。入出力の境界値をテストし、定義の置換で公開契約が変わらないことを確認する。これは今回の設計方針で、既存コード全体に徹底された慣例という判定ではない。

## クライアントとUI

| ID | 根拠と適用判断 | 確認項目 |
|---|---|---|
| F01　画面 | **明文**　[Frontendガイド](../../.github/copilot/frontend.md) と [ルート定義](../../apps/frontend-v3/src/app/router.config.tsx) を起点にする。**観察**　機能別の画面と横断的な管理画面がある。 | ページ、ルート、メニュー表示、直接アクセス時の認可、空・読込中・失敗時を個別に確認する。 |
| F02　通信 | **設定**　[共有client](../../apps/frontend-v3/src/lib/api/client.ts) の baseURL は /mapi。[Vite](../../apps/frontend-v3/vite.config.ts) の開発プロキシが /mipla2 に接続する。 | clientに渡すのはアプリ経路。/mapi や /mipla2 を重ねない。生のfetchやストリームは個別に認証・エラー処理を確認。新規コードでは応答型を明示する。 |
| F03　状態 | **明文**　機能の状態は機能単位。**観察**　[Studioの状態](../../apps/frontend-v3/src/features/studio/stores/) と [共通stores](../../apps/frontend-v3/src/stores/) が併存。 | 機能内を初期候補とし、共有寿命が必要なら既存storeを照合。キャッシュの識別、更新後の再取得、利用者切替を確認。 |
| U01　共有UI | **明文**　[UIガイド](../../.github/copilot/ui-package.md) はRadix属性、テーマトークン、公開エントリを重視。 | [共通部品](../../packages/ui/src/components/) を探し、アプリ固有の表示は機能内に残す。再利用部品の公開時はキーボード操作、role・aria・data-state、エクスポート、利用側ビルドを確認。 |

## 設定とガイドの差分

| 対象 | 調査版での判断 |
|---|---|
| 依存バージョン | ガイドにはSpring Boot 3.3の記載がある。[backend/build.gradle](../../backend/build.gradle) は3.5.16、Java 21。[package.json](../../package.json) はpnpm 11.10.0、[.node-version](../../.node-version) は24。版はテンプレートに複製せず、対象プロジェクトのビルド定義から読む。 |
| DB | ガイドの開発H2・CI MySQLという想定と異なり、[dev](../../backend/src/main/resources/config/application-dev.yml)・[e2e](../../backend/src/main/resources/config/application-e2e.yml) はPostgreSQL、[ci](../../backend/src/main/resources/config/application-ci.yml)・[test](../../backend/src/test/resources/application-test.yml) はH2のドライバー指定。実行時の上書きも確認する。 |
| UIパッケージ名 | [正式名](../../packages/ui/package.json) は @mireljs/ui-core。[Vite](../../apps/frontend-v3/vite.config.ts) は新旧両名、[TSのpaths](../../apps/frontend-v3/tsconfig.app.json) は @mirel/ui を使用。依存選択・pnpmのfilterは正式名、既存アプリ内のimportは解決設定と合わせる。[UIのCI](../../.github/workflows/ci-ui-package.yml) に旧名のfilterが残るため対象の選択を別途確認する。 |
| ワークフロー | [.agentの手順](../../.agent/workflows/standard-procedure.md) と [Copilot向けガイド](../../.github/copilot-instructions.md) にはGitHub・ADOの記載が残る。この作業は依頼者の現行ルールに従いNyaskのMIRELで記録。過去の運用文言を自動生成する指示書に複製しない。 |

## 検証の選び方

既存のテスト名から最小の関連試験を先に選び、変更領域ごとの検証に広げる。以下は実装時の候補。今回の文書調査で実行済みの項目ではない。

| 影響範囲 | 検証候補 |
|---|---|
| Java | `./gradlew :backend:test --tests '<対象クラス名>'`、`./gradlew :backend:check`。認可・DBが絡む場合、直接メソッド試験以外に実際のFilterやDBを使う経路を含める。 |
| Frontend | `pnpm --filter frontend-v3 test`、`pnpm --filter frontend-v3 lint`、`pnpm --filter frontend-v3 build`。build に tsc も含む。 |
| 共通UI | `pnpm --filter @mireljs/ui-core typecheck`、`pnpm --filter @mireljs/ui-core test` と利用アプリのbuild。 |
| 利用者の操作 | [既存ページオブジェクト](../../packages/e2e/tests/pages/) と [Playwright設定](../../packages/e2e/playwright.config.ts) を参照し、`pnpm --filter @mirelplatform/e2e test <対象spec>`。機密データをfixtureに入れない。 |
| ProMarker・MCP | [CLI契約](../../docs/promarker/04_CLI_MCP.md)、[共通MCP](../../docs/platform/mcp/README.md)、[適用ツール](../../tools/promarker-workspace/README.md) ごとに対象を分け、認可・公開範囲・版・差分・競合を検証する。 |

[PRビルド](../../.github/workflows/pr-build-verify.yml) や [E2E準備](../../.github/workflows/e2e-tests.yml) では、Dockerイメージ作成やテストを除いたビルドの工程もある。対象パス、実行ジョブ、試験ログを見て検証範囲を判定する。
