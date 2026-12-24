#!/usr/bin/env bash
set -euo pipefail
# Unknown/shared files opt in to all checks.
frontend=false backend=false all_in_one=false
while IFS= read -r -d '' path; do
  case "$path" in
    docs/*|*.md) ;;
    backend/*|gradle/*|gradlew|gradlew.bat|build.gradle|settings.gradle|gradle.properties|lombok.config)
      backend=true; all_in_one=true ;;
    apps/frontend-v3/*|packages/ui/*)
      frontend=true; all_in_one=true ;;
    Dockerfile.backend)
      backend=true ;;
    Dockerfile)
      all_in_one=true ;;
    *)
      frontend=true; backend=true; all_in_one=true ;;
  esac
done
printf 'frontend=%s\nbackend=%s\nall-in-one=%s\n' "$frontend" "$backend" "$all_in_one"
if [[ "$frontend" == true && "$backend" == false ]]; then
  echo 'codeql=["javascript-typescript"]'
elif [[ "$backend" == true && "$frontend" == false ]]; then
  echo 'codeql=["java-kotlin"]'
else
  echo 'codeql=["java-kotlin","javascript-typescript"]'
fi

docker=()
if [[ "$all_in_one" == true ]]; then
  docker+=('{"type":"all-in-one","dockerfile":"./Dockerfile"}')
fi
if [[ "$backend" == true ]]; then
  docker+=('{"type":"backend-only","dockerfile":"./Dockerfile.backend"}')
fi
(IFS=,; printf 'docker=[%s]\n' "${docker[*]-}")
