# 管理者向け ProMarker MCP

[author_mcp.py](author_mcp.py) は VS Code 等の MCP クライアントから stdio で起動する。一つのプロセスで扱うのは、管理者が起動時に指定した一つの試行計画だけ。生成は[管理者用 HTTPS API](README.md) に任せる。利用者向けの /mcp に管理操作は追加しない。

1. 作業先のリポジトリと別に信頼できる Python 3.13 仮想環境を用意し、[既存のMCP SDK](../mcp/requirements.txt) をインストールする。CLI だけを使う場合は不要。
2. 信頼した配備先のプレビューURLを PROMARKER_AUTHOR_URL、アプリ管理者の Bearer を PROMARKER_AUTHOR_TOKEN に設定する。機密情報は MCP 設定やリポジトリへ書き込まない。権限の強いトークンなので、信頼できる管理者用プロファイルに限定する。
3. [preview.py](starter/README.md) で対象、合成入力、接続先を確認する。表示された confirm を起動引数に渡す。MCP クライアントのコマンドには仮想環境内の Python、args には下記の各引数を絶対パスで設定する。Excel では同じ --workbook、--mapping、--selector も指定する。

```sh
"$PYTHON" -IB "$TOOLS/author_mcp.py" "$DRAFT" "$CASE" \
  --expected "$GOLDEN" --app "$APP_WORKTREE" --confirm "$REVIEWED_PLAN"
```

| ツール | 動作 |
| --- | --- |
| promarker_draft_plan | 送信せず、設定済みの版、指紋、入力項目名と送信先を確認 |
| promarker_draft_preview | 隔離試行し、ファイル数と入力・出力の指紋、期待値との差分を返す |
| promarker_draft_validate | 再試行し、期待値と一致し指定アプリへの衝突がない場合に valid を返す |
| promarker_draft_submit | 明示的に有効にした場合のみ。試行結果の requestSha256 と outputSha256 を request_sha256 と output_sha256 に渡し、再検証して未公開の下書き登録を申請 |

申請を有効にするときだけ起動引数に以下を加える。申請の実行にはクライアント側で人の確認を設定する。承認・公開・廃止ツールは提供しない。

```sh
--allow-submit --tenant "$TENANT" --source-ref "$ORG/$REPO@$COMMIT" --serial "$SERIAL"
```

起動時の原本と入力がメモリに固定される。編集後はプレビュー計画を再確認し、起動し直す。期待値と対象アプリは比較のたびに読み直す。AI が送信先、対象パス、トークン、公開先をツール引数で指定することはできない。衝突チェックが不要なら --app は省略できる。申請で 409 が返った場合は版の競合、serial、試行結果の変化を確認する。
