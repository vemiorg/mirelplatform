# ProMarker 未登録版の試行

MIREL#3574 と MIREL#3480 の初期実装。VS Code では [starter](starter/README.md) を独立したステンシル管理リポジトリにコピーし、参照先アプリと同じウィンドウで開く。生成処理はサーバーに限定する。通常の MCP では引き続き承認済みの版だけを生成できる。

## 管理者用 API

POST `/mipla2/apps/mste/authoring/preview` にアプリ管理者の Bearer と JSON を送る。通常の MCP トークンは使わない。サーバーで管理者ロールを検査する。既定ではルートを登録しない。

- 送信内容は files（相対パスから Base64 へのマップ）、stencilSha256（版全体の指紋）、inputs（スカラーの合成入力）。対象は独立した stencil-settings.yml と files/ 以下の UTF-8 の FTL。ファイル入力・パスワード・親版の解決・Excel は対象外。
- HTTP 本文は最大 2 MiB。ソースは計 1 MiB、設定は 64 KiB、最大 128 ファイル。出力は計 1 MiB。1プロセスあたり同時試行は2件。上流でもボディサイズ・接続時間・リクエスト頻度を制限する。
- data は mode=draft、id、serial、stencilSha256、requestSha256、files（出力パスと SHA-256）、outputs（パスからテキストへのマップ）。serial は入力値を返す。採番・公開・承認・DB保存は行わない。応答は no-store を指定し、本文や認証情報をログに出さないようプロキシ側も構成する。
- 413 はサイズ超過、422 は定義・入力・展開エラー、429 は同時数超過、503 は実行不可、504 は親プロセスの待機時間超過。拒否時はアプリ内で実行し直さない。

## サーバー運用者向け

この実装の試行先は Linux の専用検証環境。バックエンドは非特権ユーザーで起動し、そのユーザーが rootless Podman（/usr/bin/podman、リソース制限に対応した cgroup v2）を使えるようにする。端末や通常の SaaS イメージへの Podman 導入は不要。Podman が使えないコンテナ基盤ではこの機能を無効のままにする。別基盤向けのワーカー起動経路は未実装。

リポジトリルートでサーバー側の実行イメージを用意する。信頼したリビジョンからビルドし、運用者以外にイメージの更新を許可しない。

```sh
./gradlew :backend:draftWorker
podman build -f tools/promarker-authoring/Containerfile -t localhost/promarker-draft:1 backend/build/draft-worker
```

検証環境で通信遮断、読み取り専用、ホストのマウントや機密情報の受け渡しがないこと、時間・メモリ制限と終了時の破棄を確認する。試行を許可する環境だけ PROMARKER_AUTHORING_ENABLED=true を設定して再起動する。管理者と一般ユーザーで拒否・許可を確認してから利用する。テンプレートはコードとして扱う。生成結果も未承認なので実行前にレビューする。[FreeMarker の注意事項](https://freemarker.apache.org/docs/app_faq.html#faq_template_uploading)と [Podman run](https://docs.podman.io/en/latest/markdown/podman-run.1.html) を参照。

## 開発時の確認

```sh
python3 -IB tools/promarker-authoring/test_preview.py
./gradlew :backend:draftWorker :backend:test --tests '*DraftWorkerTest' --tests '*DraftPreviewControllerTest' --tests '*StencilArchiveTest'
```

上記は CLI、ワーカー本体、認可・エラー処理、公開済み版との共通処理の試験。コントローラー試験では Podman 呼び出しを置き換える。サーバー実機での確認は別途必要。
