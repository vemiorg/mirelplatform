#!/bin/bash

# mirelplatform 一括起動スクリプト
# Backend (Spring Boot) と Frontend v3 (Vite) を同時起動

echo "🚀 mirelplatform サービス起動中..."
echo "======================================"

# プロジェクトルートに移動（scriptsフォルダから実行されることを想定）
PROJECT_ROOT="$(cd "$(dirname "$0")/.." && pwd)" || exit 1
cd "$PROJECT_ROOT" || exit 1

# ログディレクトリの作成
mkdir -p logs

# 既存のプロセスを停止
echo "📋 既存プロセスの停止中..."
pkill -f "gradlew.*bootRun" 2>/dev/null || true
pkill -f "pnpm --filter frontend-v3 dev" 2>/dev/null || true
pkill -f "vite" 2>/dev/null || true
pkill -f "nuxt" 2>/dev/null || true
sleep 2

# Backend起動
echo "🔧 Backend (Spring Boot) 起動中..."
echo "   ポート: 3000"
echo "   プロファイル: dev"
echo "   ログ: logs/backend.log"

# nohup を使ってプロセスを完全に切り離す（macOS/Linux両対応）
nohup bash -c "cd '$PROJECT_ROOT' && SPRING_PROFILES_ACTIVE=dev SERVER_PORT=3000 ./gradlew --console=plain :backend:bootRun" > logs/backend.log 2>&1 &
BACKEND_PID=$!
echo "   Backend PID: $BACKEND_PID"

# Frontend 起動
echo "🎨 Frontend v3 (Vite) 起動中..."
echo "   ポート: 5173"
echo "   ホスト: 0.0.0.0"
echo "   ログ: logs/frontend.log"

# 依存関係インストール（必要時）
if [ ! -d "apps/frontend-v3/node_modules" ]; then
    echo "   📦 依存関係をインストール中..."
    if command -v pnpm >/dev/null 2>&1; then
        (cd apps/frontend-v3 && pnpm install) || true
    else
        (cd apps/frontend-v3 && npm ci --no-audit) || true
    fi
fi

# Vite 開発サーバ起動（nohup で完全に切り離し - macOS/Linux両対応）
if command -v pnpm >/dev/null 2>&1; then
    FRONTEND_CMD="cd '$PROJECT_ROOT/apps/frontend-v3' && pnpm dev"
else
    FRONTEND_CMD="cd '$PROJECT_ROOT/apps/frontend-v3' && npm run dev"
fi
nohup bash -c "$FRONTEND_CMD" > logs/frontend.log 2>&1 &
FRONTEND_PID=$!
echo "   Frontend PID: $FRONTEND_PID"

# プロセス情報を保存
echo "$BACKEND_PID" > logs/backend.pid
echo "$FRONTEND_PID" > logs/frontend.pid

echo ""
echo "起動状況を監視中..."
echo "   Backend:  tail -f logs/backend.log"
echo "   Frontend: tail -f logs/frontend.log"
rm -f logs/.backend_ready logs/.frontend_ready

node scripts/wait-for-backend.mjs --frontend || exit $?
touch logs/.backend_ready logs/.frontend_ready
echo "🎉 全サービスが正常に起動しました!"
echo "   Frontend: http://localhost:5173/"
echo "   Backend API: http://localhost:3000/mipla2"
echo "サービスを停止するには: ./scripts/stop-services.sh"
bash scripts/dev-ready.sh
