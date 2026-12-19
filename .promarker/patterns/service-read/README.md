# 既存Serviceの読取操作を試験する

[管理の入口](../../README.md)　／　[適用判断](../../rules/review.md)　／　[実装の経路](../../rules/examples.md)

**工程4の判定案**　既存の読み取り操作に回帰試験を追加する。共通にできるのは、対象メソッドと依存を特定し、合成データで条件を一つずつ変える準備。何を正解とみなすかは機能ごとに決める。以下は対象版 1fe6d788 の動作を確かめる手書きの例で、製品に含めていない。

| 比較点 | お知らせの未読件数 | Studioのモデル詳細 |
|---|---|---|
| 操作 | [AnnouncementService.getUnreadCount](../../../backend/src/main/java/jp/vemi/mirel/apps/announcement/domain/service/AnnouncementService.java) | [ModelService.getModel](../../../backend/src/main/java/jp/vemi/mirel/apps/studio/domain/service/ModelService.java) |
| 共有と依存 | 利用者・管理者のControllerがServiceを共有。公開中のお知らせ、配信対象、既読の3つのRepositoryを差し替える。 | コンストラクタの依存は5つ。読取条件を設定するのは StuModelService と FlowManageService の2つ。 |
| 入力の差 | 同じ2件を公開済みとし、テナント、個人、ロールの各条件で1件だけを配信対象にする。 | 同じモデルIDで、関連あり、関連なし、フロー取得失敗を試す。 |
| 正解 | 未読は1件。対象外だけ既読でも1件。対象内だけ既読なら0件。 | ヘッダーとフィールド・フローを保持。関連が空でもヘッダーは残る。依存先例外が空の成功に変わらない。 |
| 手書きの試験 | [AnnouncementReadPatternTest](checks/jp/vemi/mirel/apps/announcement/domain/service/AnnouncementReadPatternTest.java) | [ModelReadPatternTest](checks/jp/vemi/mirel/apps/studio/domain/service/ModelReadPatternTest.java) |

## 部品の切り分け

1. **参照するもの**　R01・B02に従い、操作を所有するServiceと注入先の型を既存コードで特定する。コンストラクタに必要な依存と、この操作で振る舞いを設定する依存を区別する。Controller、Service、Repository、DTO、DB、画面を変更しない。
2. **入力で済むもの**　お知らせの3条件は同じ試験で比較できる。対象種別ごとにテストクラスを増やす必要はない。Studioのフロー失敗は空配列と意味が異なるため、別の試験として残す。
3. **生成するなら**　新規の試験クラスを初めて作る時だけ、パッケージ、import、テスト対象と依存の準備を候補にする。試験の中身を加えた後は開発者が所有する。R05に従い、同じファイルへの再生成と既存試験への自動追記は止める。既存の共通ヘルパーで十分なら生成を見送る。
4. **人が決めるもの**　配信条件、主対象欠落時の仕様、例外をどこで変換するか。未指定の配信先やヘッダー不在を共通仕様に含めない。Service単体の結果からR02・R03のHTTP互換性や認可、R04のDB分離を保証しない。

### 既存テストとの重複を確認した結果

調査版の backend/src/test/java 配下で、@InjectMocks を含むファイルは20件、@ExtendWith(MockitoExtension.class) は36件。両方を含むファイルもある。[DynamicEntityServiceTest](../../../backend/src/test/java/jp/vemi/mirel/apps/studio/domain/service/DynamicEntityServiceTest.java) は両者を使う一方、[StuModelServiceTest](../../../backend/src/test/java/jp/vemi/mirel/apps/studio/modeler/domain/service/StuModelServiceTest.java) は自ら初期化する。既存クラスへの追加ならその方式を維持する。

新規クラスの準備には「すべての依存がモックでよい」「実物とモックが混在する」という差がある。今回のお知らせでは前者、Studioでは実物の ObjectMapper を明示的に渡した。部品化する場合は依存ごとの準備方法を入力にし、型名から実物やモックを勝手に決めない。既存の注入処理を再実装する共通基底クラスは作らない。

**次の候補**　新規テストの初回作成時に、対象クラス・依存ごとの準備方法・出力先を確定する。既存クラスとの衝突、同じ型の複数の依存、解決できない依存を確かめる。これを自動化しても、個別の期待値を記入する前の空テストは合格扱いにしない。

### プロジェクト台帳と組み合わせる場合

台帳に既にある識別子で操作を選び、その操作に属する条件行を関連付ける。下表は選択の例。表の名前や列名、Excelのレイアウトは未指定。今回の試験では合成値を直接渡しており、台帳取込APIは使っていない。

| 選択条件の例 | 参照する複数行 | 除外する行 |
|---|---|---|
| お知らせ＋未読件数取得 | テナント・個人・ロールごとの対象内外 | 同じServiceの既読更新、管理用の詳細 |
| Studio＋モデル詳細取得 | 関連あり・関連なし・フロー取得失敗 | 同じアプリのデータ詳細取得、モデル更新 |

操作が一意に解決しない場合、条件行が他の操作を指す場合、コード上の型と対応しない場合は該当箇所を返す。操作が確定しても、対象とする関連行の順序や件数を暗黙に補わない。コードで解決できる依存型や出力先を台帳に二重登録しない。

## 再現方法と結果

JDK 21 を使い、リポジトリ直下で次を実行する。

```sh
bash .promarker/patterns/service-read/verify.sh
```

[実行スクリプト](verify.sh) は HEAD の追跡内容を一時領域に展開し、このフォルダの手書き試験3ファイルを追加して対象のGradle試験を実行する。製品側の未コミット変更は含まない。既存のテストパスと競合する場合は停止する。依存が未取得なら通常のGradleリポジトリへの接続が必要。

| 確認 | 結果 |
|---|---|
| 調査版と手書き試験 | お知らせ3件、Studio 3件が成功 |
| 隔離コピーで誤りを入れた追加確認 | 配信対象件数から全既読件数を引くとお知らせ3件が失敗。フローを空に置き換えるとStudio 1件が失敗。通常の再現スクリプトではこの書き換えを行わない。 |
| 復元して再実行 | 上記6件と既存の [StuModelServiceTest](../../../backend/src/test/java/jp/vemi/mirel/apps/studio/modeler/domain/service/StuModelServiceTest.java) 2件が成功 |

[共通基盤からお知らせまでの追加3件](checks/jp/vemi/mirel/apps/announcement/controller/AnnouncementContextTest.java) は、合成した認証状態を使い、ExecutionContextFilter、AnnouncementController、GlobalExceptionHandler を MockMvc で接続する。利用者・テナント・ロールと有効ライセンスの解決、未認証時の401、引数例外時の400と errors をそれぞれ検証する。Service と Repository はモック。実際の認証チェーン、DB、実通信、画面、サーバー上の生成結果は検証範囲外。

## 追加比較

全件台帳から試験用 Java 88件を抽出。Gradle の test ソース集合は84件。別配置の4件は含まれない。標準配置で @InjectMocks を使う20件のうち3件には mockStatic もある。試験用補助クラスを含むためファイル数とケース数は分ける。

| 既存クラス | 実行したケース数 | 準備の違い |
|---|---:|---|
| MiraRateLimitServiceTest | 3 | Mockito の注入。設定の応答は操作ごとに用意 |
| SchemaManageServiceTest | 3 | Mockito の注入。下書き作成などの期待値は Studio に固有 |
| RerankerServiceTest | 8 | NoOpReranker の実物を作成し、プロバイダー一覧とフォールバックへ渡す |
| DynamicEntityServiceCsvTest | 1 | 注入に加えて TenantContext を静的に差し替え、各試験後に閉じる |

固定版 1fe6d788 を git archive で作業先の外へ展開し、Java 21 と Gradle ラッパーで実行。4クラス計15件が成功し、失敗・エラー・スキップは0件。コンパイル時に既存の非推奨警告あり。ソース集合は Gradle の projectsEvaluated で :backend の sourceSets.test.java.srcDirs と files.size() を記録。別途 tools/promarker-workspace の WorkspaceTest 15件が成功。どちらも既存試験。

```sh
./gradlew --offline --no-daemon --max-workers=2 :backend:test \
  --tests '*MiraRateLimitServiceTest' --tests '*RerankerServiceTest*' \
  --tests '*SchemaManageServiceTest' --tests '*DynamicEntityServiceCsvTest'
(cd tools/promarker-workspace && python3 -B -m unittest test_workspace)
```

T02 の適用判断は一括生成を保留。単純注入は既存 Mockito を活用する。異なる実装を含むリストや静的モックの後始末は、テストの意図を知る作成者が所有する。規約抽出後の第一候補は [API と画面の契約試験](../../inventory-rules.html#next)。
