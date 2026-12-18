# ドメイン層の依存規則
domain/ から `${forbidden}` を直接 import しない。永続化はアダプターに切り出す。
変更後に `python3 -I tools/check_boundary.py` を実行する。
