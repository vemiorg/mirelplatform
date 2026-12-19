# 3　既存機能の照合

[全体地図](inventory.md)　｜　[開発ルール候補](development.md)

以下は [調査版](https://github.com/vemiorg/mirelplatform/tree/1fe6d7884944522bec7d4d193468d14e328ad616) のソースから追った経路。実サーバーでの試験とは区別する。3例は同じ「1件を取得する」「操作を実行する」という言葉でくくると欠ける条件を示す。

## A　お知らせの未読件数と配信先

```text
AnnouncementController ──────┐                         ┌─ AnnouncementRepository
                             ├─ AnnouncementService ──┼─ AnnouncementTargetRepository
AnnouncementAdminController ─┘                         └─ AnnouncementReadRepository
```

| 操作 | 利用側から追える処理 | 見落としやすい条件 |
|---|---|---|
| 利用者が未読件数を見る | [getUnreadCount](../../apps/frontend-v3/src/lib/api/announcement.ts) → [利用者Controller](../../backend/src/main/java/jp/vemi/mirel/apps/announcement/controller/AnnouncementController.java) → [Service](../../backend/src/main/java/jp/vemi/mirel/apps/announcement/domain/service/AnnouncementService.java) の getUnreadCount | 認証済みの利用者・テナント・ロールを渡す。公開期間と配信対象を反映した一覧から既読を除く。応答は count。全件数から単純に既読件数を引くと、対象外の既読で誤る。 |
| 管理者がお知らせの詳細を見る | [getAnnouncement](../../apps/frontend-v3/src/lib/api/announcement-admin.ts) → [管理用Controller](../../backend/src/main/java/jp/vemi/mirel/apps/announcement/controller/AnnouncementAdminController.java) → 同じServiceの get と getTargets | 1リクエストで2つの照会を行い、announcement と targets を返す。配信対象の読み出しと管理者としての認可は別の問題。 |
| 既読にする／解除する | 利用者側の同じControllerから markAsRead と markAsUnread を呼ぶ | GETとは別の更新境界。既読済みの再要求、本来の対象利用者、別の利用者の状態への影響を確認する。 |

**導けること**　1 Controller・1 Service・1 Repositoryの自動割当は成立しない。対象の機能を追加するときは、操作を所有するクラス、既存メソッド、データ取得先、返す項目、権限を先に列挙する。配信先の判定はお知らせ固有で、共通の検索テンプレートに移す根拠はない。

**試験結果**　[合成データによる手書き試験](../patterns/service-read/README.md) で、配信対象外のお知らせが既読でも未読件数が変わらないことを確認した。開発者が要件を確認するまで、配信先指定なしの挙動を共通仕様にしない。

## B　Studioのモデル詳細とデータ詳細

[ルート定義](../../apps/frontend-v3/src/app/router.config.tsx) から追うと、現行の [データブラウザ](../../apps/frontend-v3/src/features/studio/data/pages/DataBrowserPage.tsx) は [modelerApi.listModel](../../apps/frontend-v3/src/features/studio/modeler/api/modelerApi.ts) を使用する。下記の lib/api/model.ts は別の参照例。合成応答を渡すと data.fields は1件で、画面が読む data.modelers は未定義だった。[画面コンポーネントでの試験](../patterns/read-contract/README.md) では0件・1件とも描画に失敗。配列名のみ合わせると0件の表示が成功しても、1件で [RecordGrid](../../apps/frontend-v3/src/features/studio/modeler/components/RecordGrid.tsx) の列は recordData.undefined になる。[StuModel](../../backend/src/main/java/jp/vemi/mirel/apps/studio/modeler/domain/entity/StuModel.java) が pk に持つ fieldId を、[画面の型](../../apps/frontend-v3/src/features/studio/modeler/types/modeler.ts) は直下に求める。影響評価は [MIREL#3578](https://nyask.vemi.jp/items/01a28c5b-63a6-7e19-bc35-e6646a1cc1e1) に分離した。

- [モデル取得](../../apps/frontend-v3/src/lib/api/model.ts) → [ModelController.get](../../backend/src/main/java/jp/vemi/mirel/apps/studio/application/controller/ModelController.java) → [ModelService.getModel](../../backend/src/main/java/jp/vemi/mirel/apps/studio/domain/service/ModelService.java)。対象はモデルID。ヘッダー、フィールド、フローを組み合わせて ModelDetailsDto を返す。1件の詳細が複数のServiceから構成される。
- [データ取得](../../apps/frontend-v3/src/lib/api/data.ts) と [DataController.getDataById](../../backend/src/main/java/jp/vemi/mirel/apps/studio/application/controller/DataController.java) の対象はモデルIDとデータID。DynamicEntityService に委譲して動的な Map を返す。同じStudio内でも、固定型と動的な結果の違いがある。
- 両方とも ApiResponse を使う。モデル取得クライアントにある `any` を今後の推奨型にはしない。検索引数を受けるだけで実際の絞り込みを保証したとも判断しない。ModelService.search は調査時点で TODO があり findAll に委譲している。

**確認項目**　IDの組、主対象が存在しない場合、関連が0件の場合、部分失敗、動的項目の型、呼び出し元が使用するレスポンス階層。Controllerだけの形から検索仕様を決めない。

## C　ProMarker自体の生成処理

1. [useGenerate](../../apps/frontend-v3/src/features/promarker/hooks/useGenerate.ts) は共有クライアントに content を渡し、生成結果の errors と files を読む。
2. [ApiController.generate](../../backend/src/main/java/jp/vemi/mirel/apps/mste/application/controller/ApiController.java) → [GenerateApi.service](../../backend/src/main/java/jp/vemi/mirel/apps/mste/domain/api/GenerateApi.java) が HTTP のデータを内部の ApiRequest と GenerateParameter に組み替える。
3. [GenerateServiceImp](../../backend/src/main/java/jp/vemi/mirel/apps/mste/domain/service/GenerateServiceImp.java) → [StructureReader](../../backend/src/main/java/jp/vemi/ste/domain/engine/StructureReader.java)・[生成器](../../backend/src/main/java/jp/vemi/ste/domain/engine/TemplateEngineProcessor.java)。ファイル入力のときに読取結果を既存パラメータに追加する。列の対応と行の採否、業務上の絞り込みは別の判断。
4. WebはファイルIDからアーカイブを取得し、プレビューと利用者の保存操作を分ける。MCPは [共通の入口](../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpGateway.java)、[公開版の制約](../../backend/src/main/java/jp/vemi/mirel/apps/mste/mcp/PublishedStencils.java)、[アーカイブ生成](../../backend/src/main/java/jp/vemi/mirel/apps/mste/mcp/StencilArchive.java) を別に確認する。Webで読める台帳がそのままMCPで利用できるとは限らない。

**確認項目**　入力型、名前の衝突、版、公開範囲、保存対象がプレビューと同一であること。既存の [アーカイブ試験](../../backend/src/test/java/jp/vemi/mirel/apps/mste/mcp/StencilArchiveTest.java)、[共通MCP試験](../../backend/src/test/java/jp/vemi/mirel/foundation/mcp/McpGatewayTest.java)、[画面試験](../../packages/e2e/tests/specs/promarker-v3/workspace-explorer.spec.ts) を起点にする。

## 残る3アプリからの反例

| 機能 | 根拠 | 共通にしない判断 |
|---|---|---|
| 認証 | [OtpController](../../backend/src/main/java/jp/vemi/mirel/apps/auth/api/OtpController.java) と [失敗時の結合試験](../../backend/src/test/java/jp/vemi/mirel/apps/auth/api/OtpLoginFailureIntegrationTest.java) | ログイン前の処理に通常のログイン必須条件を複製しない。ServiceやRepositoryが同一のアプリディレクトリにそろうとも限らない。 |
| Mira | [MiraStreamController](../../backend/src/main/java/jp/vemi/mirel/apps/mira/application/controller/MiraStreamController.java) と [AIプロバイダーの境界](../../backend/src/main/java/jp/vemi/mirel/apps/mira/infrastructure/ai/AiProviderClient.java) | イベントストリームを単発JSONの形に固定しない。接続中断、途中エラー、監査の扱いは別に検討する。 |
| Selenade | [SelenadeApiController](../../backend/src/main/java/jp/vemi/mirel/apps/selenade/application/controller/SelenadeApiController.java) と [RunTestServiceImp](../../backend/src/main/java/jp/vemi/mirel/apps/selenade/domain/service/RunTestServiceImp.java) | パッケージ名 selenade とURLの apps/arr は異なる。パッケージから経路を推測しない。 |

## レビューで決めること

| 論点 | 推奨案 | 採択前に確かめること |
|---|---|---|
| 標準の単位 | 共通の確認項目を先に採用し、URL、応答、DTOの場所、Serviceの分け方はAPI群ごとにする。 | 既存クライアントと互換であること。新規アプリの初期値は別途決定する。 |
| 同じクラスに操作を追加する場合 | クラスを丸ごと再生成せず、変更対象メソッドと試験の候補を示す。既存の実装があれば依存先として扱う。 | 既存メソッドの変更と新規ファイル作成の境界。手書きコードとの競合時に止められること。 |
| 台帳とAIの役割 | 用途・操作・既存の型やメソッド・関連・権限・試験を区別する。AIは候補と根拠を示し、確定した条件だけで選択する。 | 実際の開発でどの情報が既に管理され、誰が更新するか。実装から得られる情報の二重入力を増やさない。 |

この段階でExcelの列構成やファイル数を固定しない。既存の情報源で不足する項目を具体の変更で確かめた上で、初めて生成対象を決める。
