#!/usr/bin/env bash
# Isolated, unchanged backend plus the existing test samples. No change to project files.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd -P)
root=$(git -C "$here" rev-parse --show-toplevel)
org="$root/.promarker/tests/mirel/organization"
work=$(mktemp -d "${TMPDIR:-/tmp}/pm-gate.XXXXXXXX")
echo "Scratch $work"
rev=427b6572b8cae691c61f4c9fdb15e9771f198002
git -C "$root" archive "$rev" | tar -xf - -C "$work"
cd "$work"
./gradlew --no-daemon --max-workers=2 "$@" -I "$org/classpath.gradle" :backend:trialClasspath
python3 -B - "$org/evidence.json" <<'PY'
import json,sys
from pathlib import Path
name='OrganizationSettingsControllerReadTest.java'
Path(name).write_text(json.loads(Path(sys.argv[1]).read_text())['samples'][name])
PY
cp=$(cat runtime.txt)
mkdir tests
probe=OrganizationSettingsControllerReadTest
compile() { javac -proc:none -parameters -nowarn -cp "$cp" -d tests "$@"; }
if compile "$probe.java" >missing.log 2>&1; then echo "Unexpected standalone success"; exit 1; fi
grep -q 'ReadContract' missing.log
compile "$org/checks/RunTests.java" "$org/checks/ReadContract.java" "$org/checks/BaselineTest.java" "$probe.java"
java -cp "tests:$cp" RunTests 9 BaselineTest >existing.log 2>&1
grep 'JUnit ' existing.log
if java -cp "tests:$cp" RunTests 7 "$probe" >proposed.log 2>&1; then echo "Unexpected candidate success";exit 1;fi
grep '^JUnit ' proposed.log
grep -E '=>|MethodSource' proposed.log | head -15
python3 -B "$here/observe.py" "$work"
if [[ -f "$here/baseline.json" ]]; then
    cmp "$here/baseline.json" "$work/baseline.json"
fi
