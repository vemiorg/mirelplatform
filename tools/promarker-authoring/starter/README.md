# ProMarker 管理者ワークスペース

このフォルダを VS Code の第1ルート、対象アプリの worktree を参照用の第2ルートにする。PC 側の試行ツールは Python 3 標準ライブラリのみを使う。実行には対応する管理者 API が必要。未配備でも送信計画を確認できる。

## 商品照会の例

このフォルダの下に stencils/mirel/product-lookup/ と tests/mirel/product-lookup/ を置いた場合の操作。stencils 以下の各機能には stencil-settings.yml と files/ 以下の .ftl のみを置く。tests 以下の各機能には inputs と expected を置く。

```sh
draft=stencils/mirel/product-lookup
cases=tests/mirel/product-lookup
python3 -I preview.py "$draft" "$cases/inputs/lookup.json"
```

上は通信しない。接続時は信頼する管理者 API の完全な HTTPS URL を PROMARKER_AUTHOR_URL に設定して同じ計画を再表示する。管理者用 Bearer はシェルの履歴に残さず、秘密管理経由で PROMARKER_AUTHOR_TOKEN に渡す。アプリの作業ツリーを APP_WORKTREE に指定する。送信先・入力・ファイル一覧を確認し、表示された confirm を REVIEWED_PLAN として使う。

```sh
python3 -I preview.py "$draft" "$cases/inputs/lookup.json" \
  --expected "$cases/expected/lookup" --app "$APP_WORKTREE" --confirm "$REVIEWED_PLAN"
```

二つ目の正常例では入力を second-case.json、期待出力を expected/second-case に変更して計画からやり直す。invalid.json は入力エラーを期待する。アプリ・期待出力は端末内でのみ参照する。返却テキストは新しい一時フォルダに保存する。終了コード 0 は比較対象の差分なし、1 は差分・衝突またはエラー。比較対象を省いた場合は該当欄が null になる。比較後は不要な一時フォルダを削除する。

対象は単純な入力と UTF-8 のテンプレートのみ。試行中の serial は仮の識別子で、公開番号を予約しない。サーバーへの登録、生成物の実行やアプリへの書き込みは行わない。
