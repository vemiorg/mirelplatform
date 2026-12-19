"""Summarise the expected pre-change failures without persisting logs or local paths."""
import json
from pathlib import Path
import re
import sys

work = Path(sys.argv[1])
current = (work/'existing.log').read_text()
probe = (work/'proposed.log').read_text()
missing = (work/'missing.log').read_text()
statuses = re.findall(r'expected:<(\d+)> but was:<(\d+)>',probe)
methods = re.findall(r"methodName = '([^']+)'",probe)
if not ('ReadContract' in missing and 'JUnit 9/9 passed' in current
        and 'JUnit 4/7 passed' in probe and methods == ['getCompanySettingsByPeriod']*3
        and sorted(statuses)==[('200','405'),('400','405'),('404','405')]):
    raise ValueError('前提の変化を再評価してください')
result = dict(current='9/9', generated='4/7', missing='ReadContract',
              period=[dict(after=int(a), before=int(b)) for a,b in sorted(statuses)])
(work/'baseline.json').write_text(json.dumps(result, indent=2)+'\n')
