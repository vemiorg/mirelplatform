# mirelplatform のステンシル管理

[標準手順](workflow.md)　／　[管理者向けSkill](../.agents/skills/promarker-project-rules/SKILL.md)　／　[MIREL#3575](https://nyask.vemi.jp/items/01a28a9f-2611-7bb4-8043-d4125e08b45e)

**既存改修は保留**　[開始判定](inventory-rules.html#gate) ／ [再検証・比較手順](review/maintenance/README.md)

[調査版 1fe6d788](https://github.com/vemiorg/mirelplatform/tree/1fe6d7884944522bec7d4d193468d14e328ad616) の棚卸しと規約案をもとに、組織設定の読取5種と機能表示1種のステンシルを試作し、隔離環境で生成・試験した。管理サーバーでの試行、登録、公開、既存機能への適用は未実施。

| 読む順番 | 判断できること |
|---|---|
| [全体地図](rules/inventory.md) | アプリ、基盤、クライアント、試験、CIの関係 |
| [規約候補](rules/development.md) と [実装例・反例](rules/examples.md) | ガイド、設定、実装がどこで食い違うか |
| [12項目の適用判断](rules/review.md) | 必須・推奨・例外・保留の範囲と確認方法 |
| [既存Serviceの読取試験](patterns/service-read/README.md) | 2機能での検証結果、台帳から引く情報、生成する場合の境界 |
| [組織設定の読取](tests/mirel/organization/README.md) | Controller・Service・Repository・DTO・HTTP試験の生成範囲 |
| [機能表示](tests/mirel/feature-visibility/README.md) | 共通基盤とアプリの責務、FeatureFlagService との接続 |

## ステンシルのレビュー

| テンプレート | 変更時に守ること |
|---|---|
| [Controller](stencils/mirel/java-foundation/organization-controller/261219A/files/backend/src/main/java/jp/vemi/mirel/foundation/web/api/organization/_controllerName_Controller.java.ftl) | 同じ入口の操作をまとめ、操作ごとの Service に委譲する。 |
| [HTTP 試験](stencils/mirel/java-foundation/organization-http-test/261219A/files/backend/src/test/java/jp/vemi/mirel/foundation/web/api/organization/_controllerName_Controller_scope_Test.java.ftl) | 手書きの ReadContract で空一覧と期間指定の未取得を区別する。 |
| [Service](stencils/mirel/java-foundation/organization-service/261219A/files/backend/src/main/java/jp/vemi/mirel/foundation/organization/service/_stem_Service.java.ftl) | DTO と同じ公開項目だけを転記する。 |
| [Repository](stencils/mirel/java-foundation/organization-repository/261219A/files/backend/src/main/java/jp/vemi/mirel/foundation/organization/repository/_stem_Repository.java.ftl) | 一覧は組織 ID、単件は組織 ID と期間コードで検索する。 |
| [DTO](stencils/mirel/java-foundation/organization-dto/261219A/files/backend/src/main/java/jp/vemi/mirel/foundation/organization/dto/_stem_Dto.java.ftl) | fields に選んだ項目が応答のプロパティと一致する。 |
| [機能表示](stencils/mirel/java-application/feature-view/261219A/files/backend/src/main/java/jp/vemi/mirel/apps/_moduleName_/application/feature/_viewName_Features.java.ftl) | current() で共通サービスを1回呼び、各キーの有無を真偽値に変換する。 |

## 本体更新時の検証

本体の変更がステンシルに影響するときは、検証対象のコミットをチェックアウトし、JDK 21 と Python 3.9 以上で次の順に実行する。

```sh
python3 -B .promarker/report/build.py --check
python3 -B .promarker/report/test_report.py
.promarker/tests/mirel/feature-visibility/verify.sh --revision HEAD
.promarker/tests/mirel/organization/verify.sh --revision HEAD
```

`--revision` を省くと調査版 1fe6d788 を再現する。検証対象は指定版の製品コードと作業中のステンシル。生成結果や試験結果に差が出た場合は、表示された一時ディレクトリの evidence.json と記録を比較する。

## 継続作業

ProMarker を含む開発完了後、別セッションで採用版と CI、変更仕様、維持する挙動、生成履歴を確認する。手書きの既存クラスは置換せず、隔離先で差分を比較する。通常の AI 開発と ProMarker 併用の効率は未測定。

## このフォルダの境界

- rules/ と patterns/ が本プロジェクトの判断と根拠。管理者が扱う定義・試験データと、アプリ側の利用設定 project.json を分離する。
- [適用ツール](../tools/promarker-workspace/README.md) は .promarker/history/ に履歴を保存し、生成物からの .promarker/ への書き込みを拒否する。履歴は管理原本に含めない。
- [サーバー同梱サンプル](../backend/src/main/resources/promarker/stencil/samples/) とは独立している。ここへの保存だけでサーバーやMCPから利用可能にはならない。
