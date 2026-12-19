---
name: promarker
description: Use when generating or checking files with an approved ProMarker profile in a mirelplatform checkout, including the Python boundary-check MCP regression.
---

# ProMarker 利用手順

1. 対象リポジトリの規約と `.promarker/project.json` を読む。依頼とプロファイルの用途を照合する。このリポジトリの `boundary-check` は Python 依存規則の結合試験用。出力先は空の一時ディレクトリに限る。Java や React の機能追加に流用しない。
2. [CLI 契約](../../../docs/promarker/04_CLI_MCP.md) の接続設定を使う。URL とトークンは信頼済み環境から受け取る。秘密を表示・保存しない。検索が必要なら `search` で公開版を確認する。目的の版がなければ、他の版に切り替えず不足を報告する。
3. リポジトリのルートで `echo '{}' | python3 -I tools/mcp/mirel.py describe --profile boundary-check` を実行する。生成には `generationAllowed=true` が必要。参照項目を入力から外し、既定値を指定したい項目は入力を省略する。
4. 同じ CLI で `validate` を呼ぶ。上書きは `{"inputs":{...}}` だけを標準入力で渡す。失敗時は `errors` の項目とコードから原因を特定し、依頼から判断できるものだけ修正する。非公開の値の推測を繰り返さない。
5. 同じ入力で `preview` を実行する。出力先とファイル一覧を確認してから `generate` を実行し、ZIP は一時ディレクトリに保存する。プレビューと生成で版のハッシュと各パスの SHA-256 を照合する。不一致なら止める。
6. [差分確認ツール](../../../tools/promarker-workspace/README.md) に実際の入力 JSON、版のソース、固定したハッシュ、対象ルートを指定して `plan` を実行する。生成された指示書や CI はレビュー対象として扱う。競合時は既存ファイルを保持する。適用の承認がある計画だけを `apply --approve` に渡し、続けて `verify` を実行する。試験コード内の自動承認は隔離した一時出力専用。
7. 固有コードを実装したら、生成直後の一致検査とは別にプロジェクトの規約検査とテストを実行する。このプロファイルでは検査スクリプトの内容を確認し、`tools/mcp` を作業ディレクトリとして `python3 -I /一時出力先/tools/check_boundary.py` を実行する。プロファイルの処理層が `httpx` を直接 import すると検査は失敗する。依頼範囲に応じて PR に版、差分、検証結果、例外を記録する。入力値とトークンは含めない。
