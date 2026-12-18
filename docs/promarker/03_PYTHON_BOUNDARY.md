# Python Domain Boundary の導入

ProMarker の Sample Stencils で Python Domain Boundary を選択する。ID は `/samples/python-boundary`、版は `261218A`。対象は Python の業務コードを domain/ に置くリポジトリ。サンプル自動登録が無効な環境では管理者が登録する。

## 生成から適用まで

禁止するトップレベルモジュールを1つ指定する。既定値は sqlite3。入力は英小文字で始まる64文字以内の英小文字・数字・アンダースコアとする。生成した ZIP と同じ入力を記録した JSON を用意する。

| 生成先 | 用途 |
| --- | --- |
| AGENTS.md | 規則、変更手順、例外申請の記入例 |
| .agents/skills/check-boundary/SKILL.md | エージェントが編集後に実行する検査手順 |
| tools/check_boundary.py | Python の構文木で直接依存を検査する |
| .github/workflows/boundary.yml | PR の変更をマージ先の規則で検査する |

次はリポジトリのルートから Bash で実行する例。既存の規則との競合は [差分確認ツール](../../tools/promarker-workspace/README.md) で確認する。承認前に全4ファイルをレビューする。

```bash
tool=tools/promarker-workspace/workspace.py
source_dir=backend/src/main/resources/promarker/stencil/samples/samples/python-boundary/261218A
python3 -I "$tool" digest "$source_dir"
printf '%s\n' '{"forbidden":"sqlite3"}' > inputs.json
args=(generated.zip --root /path/to/target --id /samples/python-boundary
      --serial 261218A --inputs inputs.json --source "$source_dir"
      --digest '承認済みの版のSHA-256')
python3 -I "$tool" plan "${args[@]}"
python3 -I "$tool" apply "${args[@]}" --approve '確認したplan_sha256'
python3 -I "$tool" verify "${args[@]}"
```

## 検査と例外承認

対象リポジトリのルートで `python3 -I tools/check_boundary.py` を実行する。終了コード 0 は成功、1 は禁止依存、2 は検査対象なし・リンク・構文エラー・不正な例外などを表す。domain/ 配下の UTF-8 の .py が対象で、コード自体は実行しない。直接の import と絶対指定の from import を検査する。動的 import や間接依存は対象外。

初回導入は規則と検査コードをローカルで検証して先にマージし、その後のPRからCIを必須にする。マージ先に検査コードがまだない状態ではこのCIは通らない。

1. 例外が必要なら、生成された AGENTS.md の例に従い .github/boundary-exceptions.json にファイルパス、import 文、理由、承認者、チケット、有効期限を記録する。
2. 管理者が例外を別PRでレビューしてからマージする。承認者名は監査用の記録で、本人確認はリポジトリ側のレビューで行う。管理者レビューを例外ファイル、検査コード、ワークフローに必須とする設定は導入先で行う。
3. 業務コードのPRではマージ先のコミットから検査コードと承認済みリストを取得する。PR側の例外は形式と期限を検査するだけで、同じPRへの許可には使わない。ローカルでは現在のチェックアウトのリストを使用する。
4. パスと文面が一致する1件だけを許可し、適用した例外をログに残す。期限は UTC で当日まで。期限が切れた場合は依存と期限切れの記録を取り除く。

ツールと検査規則の試験は `python3 -B -m unittest discover -s tools/promarker-workspace -v` で実行できる。実際に生成した検査スクリプトで試すときは PROMARKER_CHECKER にレビュー済みの絶対パスを指定する。
