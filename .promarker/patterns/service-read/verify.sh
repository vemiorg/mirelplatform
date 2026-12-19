#!/usr/bin/env bash
# Test the current handwritten examples against a clean snapshot of HEAD.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd -P)
root=$(git -C "$here" rev-parse --show-toplevel)
rev=$(git -C "$root" rev-parse --verify HEAD)
printf 'Backend snapshot %s\nHandwritten examples %s/checks\n' "$rev" "$here"
scratch=$(mktemp -d "${TMPDIR:-/tmp}/promarker-read.XXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
git -C "$root" archive "$rev" | tar -xf - -C "$scratch"

base=jp/vemi/mirel/apps
classes=(
    "$base/announcement/controller/AnnouncementContextTest"
    "$base/announcement/domain/service/AnnouncementReadPatternTest"
    "$base/studio/domain/service/ModelReadPatternTest"
)
filters=()
for name in "${classes[@]}"; do
    path="backend/src/test/java/$name.java"
    if [[ -e "$scratch/$path" || -L "$scratch/$path" || -e "$root/$path" || -L "$root/$path" ]]; then
        echo "Test path is already in use: $path" >&2
        exit 1
    fi
    mkdir -p "$scratch/$(dirname "$path")"
    cp "$here/checks/$name.java" "$scratch/$path"
    filters+=(--tests "${name//\//.}")
done
(
    cd "$scratch"
    ./gradlew --no-daemon --max-workers=2 :backend:test "${filters[@]}" \
        --tests jp.vemi.mirel.apps.studio.modeler.domain.service.StuModelServiceTest
    grep '<testsuite ' backend/build/test-results/test/TEST-*.xml
)
