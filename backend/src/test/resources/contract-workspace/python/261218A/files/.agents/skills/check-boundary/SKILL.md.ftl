---
name: check-boundary
description: domain/ の Python コードを編集するときに依存規則を確認する。
---
1. domain/ の差分を確認する。
2. python3 -I tools/check_boundary.py を実行する。
3. ${forbidden} への直接依存があればアダプターに移し、再検査する。
4. 変更ファイルと検査結果を報告する。例外が必要なら承認を求める。
