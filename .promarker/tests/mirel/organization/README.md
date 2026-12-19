# 組織管理の読取 API と HTTP 試験

[MIREL#3596](https://nyask.vemi.jp/items/01a28dc6-011b-7d15-bef9-45deee0ffe2e)　／　[隔離検証の結果と生成コード](../../../inventory-rules.html#trial)　／　[工程4の判断](../../../inventory-rules.html#proposal)

調査版 1fe6d788 の Spring MVC を対象とした試作。ステンシルは [Controller](../../../stencils/mirel/java-foundation/organization-controller/261219A/stencil-settings.yml) と [試験](../../../stencils/mirel/java-foundation/organization-http-test/261219A/stencil-settings.yml) を別々に指定できる。[Service](../../../stencils/mirel/java-foundation/organization-service/261219A/stencil-settings.yml)、[Repository](../../../stencils/mirel/java-foundation/organization-repository/261219A/stencil-settings.yml)、[DTO](../../../stencils/mirel/java-foundation/organization-dto/261219A/stencil-settings.yml) は会社・組織の設定照会専用。5部品とも版 261219A を使う。利用者向け登録・公開は行わない。

## [Java 共通基盤の範囲](../../../inventory-rules.html#domain)

mirel はプロジェクト、java-foundation は分類、organization は組織管理という業務領域。読取 API の配置は foundation.web.api.organization、Service・Repository・DTO の配置は foundation.organization の直下。ステンシル ID は /mirel/java-foundation/organization-部品名 で揃える。files/ 以下の深さは Java パッケージに従う。

| 構成 | 新しく作るもの | 既存から使うもの |
|---|---|---|
| dto | 会社設定の読取用 DTO | 既存 DTO の公開項目と Entity の型 |
| repository | 期間指定だけの Repository | CompanySettings と Spring Data |
| service | 会社設定の読取 Service | 既存の Repository と DTO |
| chain | 設定照会 Controller、HTTP 試験、各2種類の Service・Repository・DTO | Entity 2種類と手書きの試験コード |

[対象と項目](inputs/domain.json) を [構成処理](domain.py) が読み、選択した操作を対象別にまとめる。出力名は [クラス一覧](expected/domain.json) と照合する。公開項目は既存 DTO と Entity の両方の型が一致し、台帳に明記した項目に限定する。ユーザー所属には関連先の検索と変換があるので、設定照会の3部品の対象から外す。

[既存型との試験](integration/ExistingTypesTest.java) はモックを使用。[H2 での試験](integration/SettingsChainTest.java) では2組織の設定を登録し、Spring Data の検索と変換を通して HTTP の応答を検証する。H2 は PostgreSQL 互換モード。HTTP は MockMvc 単体構成で、認可、テナント境界、論理削除、実 DB、アプリ全体の経路登録は検証範囲外。実在する URL と重なるため、そのまま本体に導入しない。

## 何を再利用するか

- [既存の3操作](../../../patterns/feature-addition/proposal.json) は操作 ID から選び、[今回の選択条件](inputs/selections.json) の会社設定の期間指定は隔離先限定の仮仕様とする。ID が同じ行を2回選べない。選択順を保ち owner ごとに1ファイルへ束ね、Service は最初の出現順で重複を除く。Controller の引数を決めるとき、既存向け試験では選択されなかった操作で必要な依存も含める。
- controllerName は所有者、contract は base、services、ops を持つ JSON 文字列。試験の scope は List、Period、Read のいずれかを導く。対象版の入力に合わせた試作で、構造化 API や Excel の公開仕様は決めない。信頼する入力は上記の固定台帳だけ。単独の YAML には型の実在や操作対応の検査は含まれない。
- [共通の試験コード](checks/ReadContract.java) は手書き。API と同じ条件式から期待値を作らず、呼び出す URL、ID、値、順序、ステータスを明示する。試験部品の利用にはこのクラス、既存の Service・DTO、JUnit、Mockito、MockMvc が必要。未知の業務項目には新しい期待値が必要になる。
- 適用規約は R01、R03、R05、B01、N01、T01、T02。GET で1つの ID を受ける一覧と期間コード付き単件だけを扱う。認可・テナント・更新処理・永続化は既存機能に依存する。手書きの判定に残る値を共通定数へ移す場合、期待値は実装から独立させる。

## 再実行

リポジトリ直下で JDK 21、Python 3.9 以上、Gradle の依存を利用する。依存がキャッシュ済みの場合は次を実行する。

```sh
.promarker/tests/mirel/organization/verify.sh --offline
python3 -B .promarker/report/build.py --check
```

[実行手順](verify.sh) は 調査版 1fe6d788 のアーカイブを新しい一時ディレクトリに展開する。表示されるパスに各構成の backend/src 以下の実ファイル、junit.log、engine.log、evidence.json が残る。依存を初回取得する場合は --offline を省く。実行後の一時ディレクトリは比較のため残す。

1. [手書きの基準試験](checks/BaselineTest.java) で既存コードを先に検証する。JSON を要求して、空配列・2件を3操作、期間の未指定・該当なし・該当ありを既存の組織設定で比較する。
2. [試験用の計画処理](trial.py) で台帳を検査し、[期待ファイル一覧](expected/files.json) と照合する。[エンジン呼び出し](checks/Render.java) は StorageConfig のパスのみを隔離先へ向け、製品の StencilInputs と TemplateEngineProcessor を直接使用する。同じ条件で2回実行しパスと内容を比較する。
3. existing は既存クラスを使い、pair・period・combined では新規に作れる状況を模して専用のクラスパスを優先する。既存の同名クラスは変更しない。コンパイルとクラス指定での JUnit 実行を構成ごとに行う。生成後の実行数は重複を含む。誤った ID と2件目の値変更を仕込んだ2つのコピーで失敗の理由も照合する。
4. [記録](evidence.json) と再実行結果を比較する。変更時は差分を確認し、採用する実測だけを更新して HTML を再生成する。検査は隔離先・固定版の追跡パスに限定する。実際の適用に先立ち、未追跡・シンボリックリンク・ルート・公開項目・権限を含めて別途照合する。実運用に既存 Controller の置換は含めない。
