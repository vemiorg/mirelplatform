# ドメイン層の依存規則

domain/ の Python ファイルから `${forbidden}` を直接 import しない。永続化など外部への依存はアダプターに分離する。
リポジトリのルートで `python3 -I tools/check_boundary.py` を実行し、結果と適用された例外を報告する。

## 例外を申請するとき

.github/boundary-exceptions.json に以下の形式で申請する。これは JSON 配列で、同じパス・文の組は1回だけ許可される。

```json
[{
  "path": "domain/legacy.py",
  "statement": "import ${forbidden}",
  "reason": "旧形式のデータ移行が完了するまで",
  "ticket": "EX-123",
  "reviewer": "team-lead",
  "expires": "2030-01-31"
}]
```

例外は先に別PRで管理者の承認を受ける。期限は UTC で当日まで有効。
CI はマージ先の検査コードと例外だけを使う。ローカルの実行結果には作業中の例外も含まれる。
検査コード、例外、ワークフローは管理者レビューの対象に設定する。初回導入時はローカルで検証し、規則を先にマージする。
