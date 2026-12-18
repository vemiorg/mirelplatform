---
name: check-boundary
description: domain/ の Python コードを編集するときに依存規則を確認する。
---
1. domain/ の変更と AGENTS.md の規則を確認する。
2. ルートで `python3 -I tools/check_boundary.py` を実行する。
3. `${forbidden}` への直接依存はアダプターに移し、再検査する。
4. 適用された例外と結果を報告する。新しい例外は理由と期限を添えて別PRで申請し、自己承認しない。
