#!/usr/bin/env bash
# Test a clean Git snapshot. Only the synthetic responses cross the test boundary.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd -P)
root=$(git -C "$here" rev-parse --show-toplevel)
rev=$(python3 -B -c 'import json, sys; print(json.load(open(sys.argv[1]))["revision"])' "$here/../../report/mirel.json")
[[ "$rev" =~ ^[0-9a-f]{40}$ ]]
deps=$(cd "${PROMARKER_DEPS_ROOT:-$root}" && pwd -P)
scratch=$(mktemp -d "${TMPDIR:-/tmp}/promarker-contract.XXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
git -C "$root" archive "$rev" | tar -xf - -C "$scratch"
cd "$scratch"
for folder in pnpm-lock.yaml apps/frontend-v3/package.json packages/ui/package.json; do
    cmp "$folder" "$deps/$folder"
done
for folder in apps/frontend-v3 packages/ui; do
    test -d "$deps/$folder/node_modules"
    mkdir "$folder/node_modules"
    for entry in "$deps/$folder/node_modules/"*; do
        ln -s "$entry" "$folder/node_modules/"
    done
done
test ! -e backend/src/test/java/ReviewEnvelopeTest.java

cp "$here/ReviewEnvelopeTest.java" backend/src/test/java/
for name in contract.review.test.tsx read-contract.ts operations.json; do
    target="apps/frontend-v3/src/$name"
    if [[ -e "$target" || -L "$target" ]]; then
        echo "Test path already exists: $target" >&2
        exit 1
    fi
    cp "$here/$name" "$target"
done
echo "Revision $rev"
./gradlew --no-daemon --max-workers=2 :backend:test --tests ReviewEnvelopeTest
python3 -B - <<'PY'
import xml.etree.ElementTree as ET
suite = ET.parse('backend/build/test-results/test/TEST-ReviewEnvelopeTest.xml').getroot()
assert [suite.get(x) for x in ('tests','skipped','errors','failures')] == ['10','0','0','0']
expected = {'anonymous()'} | {f'{key}({n})' for key, values in
           [('unread',[0,1,99,100]),('model',[0,1]),('choices',[0,1,2])] for n in values}
actual = {c.get('name') for c in suite.findall('testcase')}
assert actual == expected, actual ^ expected
print('MockMvc 10/10')
PY
cd apps/frontend-v3
node node_modules/vitest/vitest.mjs run src/contract.review.test.tsx --maxWorkers=1 --no-file-parallelism --reporter=verbose --reporter=json --outputFile.json="$scratch/results.json"
python3 -B - "$scratch/results.json" <<'PY'
import json,sys
r = json.load(open(sys.argv[1]))
assert r['numTotalTests'] == r['numPassedTests'] == 45
assert len(r['testResults']) == 1
actual = {t['title'] for t in r['testResults'][0]['assertionResults']}
expected = {f'{page} {variant} {size}' for page in ['browser','edit']
            for variant in ['current','rename','project'] for size in (0,1)}
expected.update(f'unread count {n} reaches the notification badge' for n in (0,1,99,100))
expected.update(f'choices through the real selector {n}' for n in (0,1,2))
expected.update(f'empty fallback conceals {kind}' for kind in ('null','absent'))
expected.update(f'rejects choice mismatch {case}' for case in ('order','dropped row','mismatched text','missing target'))
expected.update(f'bad second choice {case}' for case in ('missing ID','numeric name'))
assert len(actual)==45 and expected <= actual, expected - actual
print('Vitest 45/45 (includes expected failures of the current UI contract)')
PY
