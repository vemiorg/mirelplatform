#!/usr/bin/env bash
# Codex Cloud dev template only. The template provides the JDK, app Compose file and dependencies.
set -euo pipefail
cd "$(dirname "$0")/.."
preview=${1:-}
preview=${preview%/}
case ${2:-} in
  ''|--report|rebuild) ;;
  *) echo 'usage: cloud-dev-up.sh PREVIEW_URL [--report|rebuild]' >&2; exit 2 ;;
esac
[[ $preview =~ ^https://[a-zA-Z0-9-]+--5173--preview\.chatgpt\.site$ ]] || {
  echo '現在の 5173 HTTP Preview URL を指定してください。' >&2
  exit 2
}
export __VITE_ADDITIONAL_SERVER_ALLOWED_HOSTS="${preview#https://}"
export CORS_ALLOWED_ORIGINS="http://localhost:5173,http://127.0.0.1:5173"
for ip in $(hostname -I); do
  if [[ $ip != *:* ]]; then CORS_ALLOWED_ORIGINS+=",http://$ip:5173"; fi
done
CORS_ALLOWED_ORIGINS+=",$preview"
export APP_VERSION="$(cat VERSION)" NODE_BIN="$(readlink -f "$(command -v node)")"
dc=(docker compose -f /workspace/.mirel-dev/cloud.yml -f scripts/compose.cloud-dev.yaml)
if [[ ${2:-} != --report ]]; then
  [[ -s "backend/build/libs/backend-$APP_VERSION.jar" ]] || {
    echo '先に ./gradlew :backend:bootJar を実行してください。' >&2
    exit 1
  }
  [[ $("${dc[@]}" config --format json | node -p "JSON.parse(require('fs').readFileSync(0)).services.api.environment.SPRING_PROFILES_ACTIVE") == dev ]] || {
    echo 'dev プロファイル専用です。' >&2
    exit 1
  }
  docker compose -f docker-compose.dev.yml up -d --wait --wait-timeout 120
  if [[ ${2:-} == rebuild ]]; then
    "${dc[@]}" up -d --no-deps --force-recreate api
  fi
  "${dc[@]}" up -d --wait --wait-timeout "${BACKEND_STARTUP_TIMEOUT_SECONDS:-600}"
fi
node scripts/wait-for-backend.mjs --frontend
base=http://127.0.0.1:5173
curl -fsS --max-time 10 -H "Host: $__VITE_ADDITIONAL_SERVER_ALLOWED_HOSTS" "$base/login" | grep -q mirelplatform
for origin in "$preview" http://127.0.0.1:15173; do
  curl -fsS --max-time 10 -H "Origin: $origin" "$base/mapi/auth/health" | grep -qx OK
done
echo "mirel ready  $preview/login"
bash scripts/dev-ready.sh --cloud
