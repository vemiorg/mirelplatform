#!/bin/bash

# モノレポ起動状況監視スクリプト

# プロジェクトルートに移動（scriptsフォルダから実行されることを想定）
PROJECT_ROOT="$(dirname "$0")"/.. 
cd "$PROJECT_ROOT"

echo "=========================================="
echo "🚀 mirelplatform モノレポ起動状況監視"
echo "=========================================="
echo "📅 $(date)"
echo ""

# コンテナや JAR 起動時も、クライアントが利用する HTTP 経由で判定する。
node scripts/wait-for-backend.mjs --check --frontend
status=$?
echo ""

# ログファイル確認
echo "📄 ログファイル状況:"
if [ -f "logs/backend.log" ]; then
    echo "✅ logs/backend.log: $(wc -l < logs/backend.log) 行"
    echo "   最新: $(tail -n 1 logs/backend.log 2>/dev/null | cut -c1-80)..."
else
    echo "❌ logs/backend.log: 見つかりません"
fi

if [ -f "logs/frontend.log" ]; then
    echo "✅ logs/frontend.log: $(wc -l < logs/frontend.log) 行"
    echo "   最新: $(tail -n 1 logs/frontend.log 2>/dev/null | cut -c1-80)..."
else
    echo "❌ logs/frontend.log: 見つかりません"
fi

echo ""

# アクセス先表示
echo "🌐 アクセス先:"
echo "   Frontend: http://localhost:5173/"
echo "   ProMarker (v3 UI 予定地): http://localhost:5173/"
echo "   Backend API: http://localhost:3000/mipla2"
echo ""

if [ "$status" -ne 0 ]; then
    echo "起動中の場合は再起動せず、次のコマンドで待機してください。"
    echo "   node scripts/wait-for-backend.mjs --frontend"
fi
echo "=========================================="
exit "$status"
