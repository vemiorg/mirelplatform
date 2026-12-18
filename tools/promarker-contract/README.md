# ProMarker の入力契約試験

[構造化パラメータ案](../../docs/promarker/05_STRUCTURED_INPUTS.md) の例を Python 3.13 で検証する。製品の接続設定、実台帳、認証情報は不要。

リポジトリのルートから実行する。

```bash
venv="$(mktemp -d)/venv"
python3.13 -m venv "$venv"
"$venv/bin/python" -m pip install -r tools/promarker-contract/requirements.txt
"$venv/bin/python" -B -m unittest discover -s tools/promarker-contract -v
```

- [テーブル](table/input.json) と [メニュー](menu/input.json) の例で MCP SDK のメモリ内セッションを使い、describe と validate を呼ぶ。stencil-settings.yml は JSON 形式で記述した試験用の宣言。契約の pin は設定とスキーマだけを対象にする。
- [試験](test_contract.py) が一時ディレクトリに複数テーブルを含む xlsx を作り、ファイルのバイト列を HTTP モックへ送る。元ファイルとの一致を検査し、対象テーブルの列と索引が直接指定と同じになることを確認する。型違いのセルは空行と別テーブルの行を含む元位置まで照合する。
- [試験用変換器](contract.py) は固定の Definitions シートと単一列索引を扱う。テストデータ以外を開かない。リポジトリの探索、実 HTTP、認証・保存・失効、任意ブックの防御、プレビュー・生成はこの試験の対象外。製品サーバーの代わりに起動するものではない。
