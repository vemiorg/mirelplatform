# 1　全体地図

[入口](../README.md)　｜　[開発ルール候補](development.md)　｜　[機能の照合](examples.md)

対象は `1fe6d7884944522bec7d4d193468d14e328ad616`。[全件台帳](../inventory-rules.html#inventory) と [JSON](../inventory-files.json) に全追跡パス1,198件（5,420,492バイト、1,197種類の内容）を収録。.node-version と .nvmrc は内容が同じでも別行にした。テキスト1,192件、PNG 3件、ICO・JAR・class 各1件。作業ツリー固有の .promarker/ と .agents/ の草案・作業用一時ファイルは対象版の外にある。

45区分で内容と配置から役割を推定し、うち84ファイルの役割を個別指定した。資料本文から直接参照する114件と、引用していない1,084件を分けた。直接引用は個々の機能全体の動作保証を意味しない。Java・JS・TS の明示参照から解決した1,964組は静的な候補。参照0件でも起動登録や同一パッケージからの利用はあり得る。

Java 645件は本体557件、backend/src/test/java に84件、backend/test/java に4件。後者には FunctionResolverTest などがあり、ルートと backend の build.gradle にこのパスの追加指定は見当たらない。隔離した固定版で Gradle の test ソース集合を取得し、backend/src/test/java の84件のみが対象であることを実測した。全件の試験実行は行っていない。標準の試験ディレクトリには別途 ReDoSCheck.class が1件ある。

[全体構成と接続先](../inventory-rules.html#overview)　／　[共通基盤の責務と適用条件](../inventory-rules.html#platform)　／　[各アプリの処理経路](../inventory-rules.html#map)

[工程2の9つの比較](../inventory-rules.html#comparisons) に1,013件が該当し、185件が対象外。各ファイルの comparisons は比較IDと分類の対応を示す。対象外は空のオブジェクト。初回の --inventory-only は比較前なのでこの項目を持たない。引用数とは独立した集計で、該当するだけでは規約の採用や適合を意味しない。

## 変更が伝わる境界

| 範囲 | 件数 | 担当と入口 |
|---|---:|---|
| [backend](../../backend/) | 721 | Gradleのサブプロジェクト。Java本体557、main resources 65、src/test 94、旧test直下4、ビルド定義1 |
| [apps/frontend-v3](../../apps/frontend-v3/) | 282 | Reactクライアント。src 263のうち機能ディレクトリ209。画面・フック・通信・共通状態の位置を調べる |
| [packages/ui](../../packages/ui/) | 54 | 共有UI、テーマ、公開エントリ、コンポーネントテスト。利用側のビルドも確認する |
| [packages/e2e](../../packages/e2e/) | 53 | Playwrightの実行設定・ページ操作・ユーザーシナリオ。tests以下49 |
| [tools](../../tools/) | 11 | MCP利用ツールと生成物の差分・適用ツール。API提供側とは別の変更対象 |
| [scripts](../../scripts/) と [gradle](../../gradle/) | 19 | 起動、ビルド、E2E補助、バージョン同期、Gradleラッパー |
| [docs](../../docs/) と [.github](../../.github/) | 23 | ProMarker、共通MCP、CIの仕様・ガイド・ワークフロー |
| ルートと開発環境 | 35 | ルート直下のファイル、.agent、.vscode、.devcontainer。ワークスペース境界、起動・配備、開発支援 |

### サーバー側

[Java本体](../../backend/src/main/java/jp/vemi/) は `mirel` 498、`framework` 34、`extension` 14、`ste` 11。mirel 内では apps 256 と foundation 204 が中心。security、config、起動・初期化も別にある。RESTコントローラーの宣言を含む38ファイルのうち、apps は19、foundation は17、security と framework は各1。アプリ配下だけを検索すると共通APIを見落とす。

| apps配下 | Java | REST | Service注釈 | Service型のinterface | JpaRepository継承 | 同じテストパッケージのJava |
|---|---:|---:|---:|---:|---:|---:|
| [announcement](../../backend/src/main/java/jp/vemi/mirel/apps/announcement/) | 15 | 2 | 1 | 0 | 3 | 0 |
| [auth](../../backend/src/main/java/jp/vemi/mirel/apps/auth/) | 7 | 1 | 0 | 0 | 0 | 2 |
| [mira](../../backend/src/main/java/jp/vemi/mirel/apps/mira/) | 129 | 7 | 20 | 0 | 12 | 28 |
| [mste](../../backend/src/main/java/jp/vemi/mirel/apps/mste/) | 39 | 2 | 9 | 5 | 1 | 2 |
| [selenade](../../backend/src/main/java/jp/vemi/mirel/apps/selenade/) | 23 | 1 | 2 | 1 | 1 | 0 |
| [studio](../../backend/src/main/java/jp/vemi/mirel/apps/studio/) | 43 | 6 | 10 | 0 | 7 | 9 |

テスト列は `backend/src/test/java/jp/vemi/mirel/apps/<同名>/` 以下。0は別パッケージ、結合試験、ブラウザー試験の不在を意味しない。auth のように機能を他パッケージに委譲する構成もある。

### ブラウザー側と配布物

[features](../../apps/frontend-v3/src/features/) には studio 65、promarker 34、mira 27、stencil-editor 22、admin 20、auth 18、home 8、organization 5、error 4、catalog・saas-status・sitemap が各2。サーバーの6アプリと一対一対応していない。ProMarkerの生成画面と編集画面は別の機能ディレクトリ。お知らせは管理画面と共通APIクライアントを横断する。

- [ルート](../../apps/frontend-v3/src/app/router.config.tsx)、[ナビゲーション](../../apps/frontend-v3/src/app/navigation.schema.ts)、[APIクライアント](../../apps/frontend-v3/src/lib/api/client.ts)、[共有UI](../../packages/ui/src/index.ts) を別々に確認する。
- [バックエンドのリソース](../../backend/src/main/resources/) にはDB・設定・プロンプト・同梱ステンシル・MCPなどがある。Javaソースだけでは稼働条件は決まらない。
- ビルドは [Gradle](../../settings.gradle) と [pnpm](../../pnpm-workspace.yaml) の2系統。[Dockerfile](../../Dockerfile) と [バックエンド単体](../../Dockerfile.backend) も分かれている。

## 数え方

固定版で `git ls-tree -r -z --name-only 1fe6d788` のNUL区切りのパスを使用する。ディレクトリは接頭辞一致、Javaは拡張子 .java に限定。REST・Serviceは行頭の空白を許した `@RestController` と `@Service`、interfaceは `interface 名前Service`、JpaRepositoryは `extends JpaRepository` を単語境界で照合したファイル数。注釈や型が複数あっても1ファイル1件。継承による間接利用や実行時のBean数は含めない。

調査後に新しいルールを採用する際は、対象版を更新し、前提となるパスやシンボルがまだ有効か再確認する。
