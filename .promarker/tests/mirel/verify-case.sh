#!/usr/bin/env bash
# Run the current templates against the recorded product revision or an explicit Git ref.
set -euo pipefail
here=$1
shift
root=$(git -C "$here" rev-parse --show-toplevel)
source_ref=1fe6d7884944522bec7d4d193468d14e328ad616
if [[ ${1:-} == --revision ]]; then
  source_ref=${2:?Git revision required}
  shift 2
fi
rev=$(git -C "$root" rev-parse --verify --end-of-options "$source_ref^{commit}")
work=$(mktemp -d "${TMPDIR:-/tmp}/mirel-case.XXXXXXXX")
echo "Testing $rev in $work"
git -C "$root" archive "$rev" | tar -xf - -C "$work"
cd "$work"
printf '%s\n' "$rev" >source-revision
./gradlew --no-daemon --max-workers=2 "$@" -I "$here/../organization/classpath.gradle" :backend:trialClasspath
python3 -B "$here/trial.py" "$work"
if [[ -f "$here/evidence.json" ]]; then
  python3 -B - "$here/evidence.json" "$rev" <<'PY'
import json, sys
from pathlib import Path

expected = json.loads(Path(sys.argv[1]).read_text())
actual = json.loads(Path('evidence.json').read_text())
expected['revision'] = sys.argv[2]
if actual != expected:
    raise SystemExit('Review changed evidence in ' + str(Path.cwd()))
PY
fi
