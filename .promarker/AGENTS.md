# プロジェクトのステンシルを管理する作業

**既存改修は保留。** ProMarker を含む開発完了後、別セッションで [開始判定](inventory-rules.html#gate) と [比較手順](review/maintenance/README.md) を再評価する。既存機能の変更・試作の追加はこのゲートに含めない。

- 既存実装から規約を整理し、ステンシルを設計・改訂するときは [標準手順](workflow.md) と [現在地](README.md) を読む。Codex 用の入口は [promarker-project-rules](../.agents/skills/promarker-project-rules/SKILL.md)。
- 管理資料、試験用の合成データ、生成対象を分ける。利用側の project.json と history/ を調査結果で上書きしない。
- 実例の検証は隔離して行う。試験用の手書きコードを製品のテストに組み込む場合も、適用先の差分を別途確認する。
