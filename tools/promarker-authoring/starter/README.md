# ProMarker 管理者ワークスペース

このフォルダを VS Code の第1ルート、対象アプリの worktree を参照用の第2ルートにする。PC 側の試行ツールは Python 3 標準ライブラリのみを使う。実行には対応する管理者 API が必要。未配備でも送信計画を確認できる。

## 商品照会の例

このフォルダの下に stencils/mirel/product-lookup/ と tests/mirel/product-lookup/ を置いた場合の操作。stencils 以下の各機能には stencil-settings.yml と files/ 以下の .ftl、構造化版では schema.jsonを置く。tests 以下の各機能には inputs と expected を置く。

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

対象は単純入力、構造化 JSON、合成 XLSX と UTF-8 のテンプレート。試行中の serial は仮の識別子で、公開番号を予約しない。サーバーへの登録、生成物の実行やアプリへの書き込みは行わない。

## 構造化 JSON と Excel の試行

JSON は inputs の中身だけを指定する。公開版の pin や previewToken は不要。設定の inputContract.schemaSha256 と schema.json が一致すること。入力例、期待出力、台帳、認証情報は版ディレクトリの外に置く。

合成 Excel の例では手入力側のケースに module と options を書き、table と indexes はシートから選ぶ。両方で同じ項目を指定すると拒否される。

```sh
python3 -I preview.py stencils/example/table tests/table/manual.json \
  --workbook tests/table/synthetic.xlsx --mapping table-and-indexes-v1 \
  --selector '{"tableId":"product"}'
```

このコマンドは計画の表示のみ。--confirm を付けると、選択条件に関係なく **Excel 原本全体** を送る。サーバーで対象行を抽出するため、全シートに合成データだけを使う。ファイル名・サイズ・ハッシュと宛先を確認する。原本、選択条件、入力、定義、宛先を変更すると前の確認値は無効になる。入力に誤りがあればエラーコードと該当する JSON ポインターやセルを確認する。

## 確定した版を下書きとして申請する

確定した serial で再度試行し、差分と衝突を確認する。試行結果の serial・requestSha256・outputSha256 を使う。出所は定義を保管したリポジトリ名とコミットの完全な SHA を指定する。これは申請者の申告であり、承認者が該当コミットの内容と照合する。

```sh
python3 -I preview.py "$draft" "$cases/inputs/lookup.json" --submit \
  --tenant "$TENANT" --source-ref "$ORG/$REPO@$COMMIT" --serial "$SERIAL" \
  --reviewed-request "$REQUEST_SHA256" --reviewed-output "$OUTPUT_SHA256"
```

Excel を使った場合は試行時と同じ引数を付ける。上記は計画表示まで。申請先と出所を確認したうえで同じ引数に --confirm と今回の confirm 値を付ける。試行時の confirm は使えない。変更があれば試行からやり直す。登録は未公開のまま行われ、承認・公開には別の手続きが必要。
