---
name: backend-startup
description: Use when starting or checking the mirelplatform Spring Boot dev backend, including バックエンド起動, bootRun, slow startup, connection refused, HTTP 503, or a timeout before API testing.
---

# バックエンドの起動と待機

API を使う作業が決まったら早めに起動し、待ち時間に独立した調査や実装を進める。以下はリポジトリルートで実行する（Java 21、Node.js 22 以上）。Playwright の自動起動を使う場合は dev を別途起動しない。

## Codex Cloud の開発テンプレート

`/workspace/.mirel-dev/cloud.yml` がある場合はこの手順を使う。毎回 `cloud_environment.environment_status` で現在の HTTP 5173 の URL と SSH 22 の有無、`environment_id` を取得する。

1. 稼働中は `bash scripts/cloud-dev-up.sh "$PREVIEW_URL" --report` で確認する。起動中なら待つ。未起動または新しい環境で Origin が変わった場合は、依存関係と現在の VERSION の bootJar を準備して `bash scripts/cloud-dev-up.sh "$PREVIEW_URL"` を実行する。再ビルドした同じ版の JAR を反映するときだけ末尾に `rebuild` を指定する。
2. 準備完了時はログイン画面のリンク、「パスワードでログイン」、開発用 admin と初期パスワードの参照先を本人に案内する。サンプルの有無が不明な場合は DB の状態を確認する。パスワードや Cookie はログに出さない。
3. SSH が有効なら、レポートの ENV_ID を最新の値に置き換え、鍵指紋と Mac 専用の転送コマンドも案内する。Mac の 5173 は使用しない。Mac 側の動作確認と Cloud 内の確認は区別する。

## 1. 既存の起動を確認

`node scripts/wait-for-backend.mjs --check` で一度だけ確認する。終了コード 0 は `http://127.0.0.1:3000/mipla2/actuator/health` が HTTP 200 かつ JSON 最上位の `status` が `UP`。対象の環境・版であればそのまま使う。

| 観測した状態 | 次の操作 |
| --- | --- |
| 接続拒否、HTTP 503、DOWN | タスク、プロセス、コンテナ、起動ログを確認。ビルド中・初期化中なら 3 へ。 |
| 3000 番を別のサービスが使用中 | 接続先を `ss -ltnp 'sport = :3000'` または `lsof -nP -iTCP:3000 -sTCP:LISTEN` で確認する。起動タスクは既存プロセスを停止するため実行しない。 |
| 未起動でポートも空いている | 2 へ。 |

プロセスは `pgrep -f 'bootRun|MiplaApplication'`、コンテナは `docker ps` で確認する。

## 2. 未起動のときだけ一度起動

開発用 PostgreSQL・Redis・Mailpit が必要なら `docker compose -f docker-compose.dev.yml up -d --wait` を実行する。VS Code ではタスク **Backend: Start Spring Boot** を使う。それ以外では別の長時間実行セッションで次を実行し、セッションを維持する。

```bash
mkdir -p logs
set -a
if [ -f .env ]; then . ./.env; fi
set +a
SPRING_PROFILES_ACTIVE=dev SERVER_PORT=3000 ./gradlew --console=plain :backend:bootRun >logs/backend.log 2>&1
```

## 3. API 利用前に準備完了を確認

別セッションで `node scripts/wait-for-backend.mjs` を実行する。既定は最大 600 秒、各リクエストは最長 5 秒、再試行間隔は 5 秒。約 30 秒ごとに状態を表示する。ツールが途中で制御を返したら同じセッションを継続して確認する。成功したらすぐに次の作業へ進む。

- 起動元の出力または `tail -n 80 logs/backend.log` に今回の `BUILD FAILED` や `APPLICATION FAILED TO START` があれば、待機を切り上げて原因を調べる。
- タイムアウトは監視の終了。起動処理は停止しない。ログと `docker compose -f docker-compose.dev.yml ps` を確認し、処理が進んでいれば `BACKEND_STARTUP_TIMEOUT_SECONDS=900 node scripts/wait-for-backend.mjs` で監視だけ続ける。503 が続く場合は `curl -sS --max-time 5 -i http://127.0.0.1:3000/mipla2/actuator/health` で各コンポーネントを確認する。
- 待機のために `start-services.sh` や起動タスクを再実行すると既存の処理が中断される。原因を解消し、停止を確認してから再起動する。
