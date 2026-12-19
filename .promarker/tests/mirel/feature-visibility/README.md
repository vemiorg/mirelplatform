# mirel の機能表示

[MIREL#3604](https://nyask.vemi.jp/items/01a28e0f-4d6b-73cc-b5f2-2b3e61051023)　／　[目標配置](../../../inventory-rules.html#architecture)　／　[生成コードと結果](../../../inventory-rules.html#visibility)

**生成対象はアプリ側の2クラスのみ。** [FeatureVisibilityService](fixtures/FeatureVisibilityService.java) は共通基盤の契約を試す手書きの実装で、製品には未導入。実際の適用には、基盤担当が提供する同じ契約の Bean が必要になる。

| 所有者 | 対象 | 固定するもの | 個別に与えるもの |
|---|---|---|---|
| 基盤担当 | 共通サービス（試験用） | 実行コンテキスト、FeatureFlagService、取得単位、空の扱い | なし。利用者・テナントは実行時に求める |
| アプリ担当 | [feature-view](../../../stencils/mirel/java-application/feature-view/261219A/stencil-settings.yml) | 基盤の参照、キーごとの真偽値、取得ごとの評価 | モジュール、アプリ ID、表示項目、参照キー |

[選択](selection.json) で mste と promarker の組を固定し、[初期データ](../../../../backend/src/main/resources/db/data/system/mir_feature_flag.csv) のアプリ ID と機能キーで該当行を1件に絞る。構造化 API への登録前の試作で、検査済み JSON を文字列で渡す。各 View の取得につき1回照会する。

管理側にある [現行の Service](../../../../backend/src/main/java/jp/vemi/mirel/foundation/web/api/admin/service/FeatureFlagService.java) を呼ぶのは基盤側の1クラス。既存の管理用・利用者用 Controller は現行のまま。目標は照会処理を foundation.featureflag.service に集め、管理者固有の操作は管理の入口に残すこと。基盤担当は両入口の移行前後でそれぞれ期待値を照合する。呼出先が変わってもアプリ側の View は維持する。

現行のアプリ別検索は既定値、利用者、テナント、削除状態を参照する。ExecutionContext.hasFeature は事前設定された一覧に依存し、対象版の ExecutionContextFilter はその一覧を設定していない。試作では既存の利用者用 Controller と同じ検索を選んだ。利用者またはテナントが欠けるときに表示候補を空にするのは今回の設計案。未ログイン利用の要件は機能担当が決定する。

## 検証

調査版 1fe6d788、JDK 21、Python 3.9 以上。依存取得済みならリポジトリ直下で次を実行する。

```sh
.promarker/tests/mirel/feature-visibility/verify.sh --offline
python3 -B .promarker/report/build.py --check
```

[照合処理](trial.py) が [出力先](expected.json) と生成物を比較し、実エンジンでの2回の一致とコンパイルを検査する。入力検査は試験用の選択処理が担当する。[JUnit](VisibilityTest.java) はモック4件、H2 から現行の Service・Repository を通す1件。[実測](evidence.json) の更新時は既存記録と隔離先の差を照合する。
