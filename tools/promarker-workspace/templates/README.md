# ステンシル管理

[作業手順](workflow.md) に沿って、本プロジェクトの規約とステンシルを管理する。初期状態では未採択・未公開。

| 場所 | 内容 |
|---|---|
| rules/ | 規約候補、実装例、反例、採否と根拠 |
| patterns/ | 変更パターン、保護する手書き部分、必要な試験 |
| stencils/組織/機能/ | 版の原本。stencil-settings.yml、files/、必要なら schema.json |
| tests/組織/機能/ | 合成入力 inputs/ と独立に作った期待値 expected/ |

原本と試験データを分離し、履歴 history/ はローカルに限定する。利用設定 project.json のプロファイルは公開版を選択するときだけ使う。
