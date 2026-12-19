"""Generate two consumers against a hand-written service fixture in an isolated archive."""
from pathlib import Path
import csv
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys

HERE = Path(__file__).resolve().parent
PM = HERE.parents[2]
sys.path.insert(0, str(PM/'report'))
from build import git, scan, unique
from additions import check, collisions
from architecture import fingerprint

ROOT = 'backend/src/main/java/jp/vemi/mirel/'
APP = '/mirel/java-application/feature-view'
CSV = 'backend/src/main/resources/db/data/system/mir_feature_flag.csv'


def plan(data, tree):
    app = data['applicationId']
    module = data['moduleName']
    check(re.fullmatch('[a-z][a-z0-9]{0,40}',module) and
          any(p.startswith(ROOT+'apps/'+module+'/') for p in tree), 'module')
    check(app == 'promarker' and module == 'mste', 'application binding')
    catalog = list(csv.DictReader(io.StringIO(tree[CSV].decode('utf-8-sig'))))
    jobs = []
    check(data['views'], 'empty selection')
    for view in data['views']:
        name = view['name']
        fields = view['fields']
        check(re.fullmatch('[A-Z][a-zA-Z0-9]{0,50}',name), 'view name')
        check(fields and len({f['name'] for f in fields}) == len(fields)
              and len({f['key'] for f in fields}) == len(fields), 'selection')
        for field in fields:
            check(re.fullmatch('[a-z][a-zA-Z0-9]{0,49}',field['name']), 'field')
            check(sum(r['application_id'] == app and r['feature_key'] == field['key']
                      for r in catalog) == 1, 'unknown or ambiguous key')
        jobs.append(dict(stencilCanonicalName=APP, serialNo=data['serial'], moduleName=module,
                         applicationId=app, viewName=name, fields=json.dumps(fields),
                         target=ROOT+'apps/'+module+'/application/feature/'+name+'Features.java'))
    issue = collisions(tree, [job['target'] for job in jobs])
    check(not issue,issue)
    return jobs


def verify(work):
    data = json.loads((HERE/'selection.json').read_text(),object_pairs_hook=unique)
    data['revision'] = (work/'source-revision').read_text().strip()
    _, tree = scan(data)
    jobs = plan(data,tree)
    fields = data['views'][0]['fields']
    for change, reason in [
            (dict(moduleName='../other'), 'module'),
            (dict(applicationId='mirelplatform'), 'application binding'),
            (dict(views=[]),'empty selection'),
            (dict(views=[dict(name='A',fields=fields*2)]),'selection'),
            (dict(views=[dict(name='B',fields=[dict(name='other',key='themes_switcher')])]),'unknown'),
            (dict(views=data['views']*2),'出力重複')]:
        try:
            plan(dict(data,**change),tree)
        except ValueError as e:
            check(reason in str(e), str(e))
        else:
            raise AssertionError(reason)
    try:
        plan(data, {**tree, jobs[0]['target']: b'existing'})
    except ValueError as e:
        check('既存パス' in str(e),str(e))
    else:
        raise AssertionError('existing output')
    expected = json.loads((HERE/'expected.json').read_text())
    check([j['target'] for j in jobs] == [ROOT+p for p in expected], 'paths')
    p = APP.lstrip('/')
    src = PM/'stencils'/p
    settings = (src/data['serial']/'stencil-settings.yml').read_text()
    check('    id: '+APP+'\n' in settings and
          '    categoryId: '+APP.rsplit('/',1)[0]+'\n' in settings, 'category')
    shutil.copytree(src,work/'standard'/p)
    cp = (work/'runtime.txt').read_text().strip()
    classes = work/'visibility'
    classes.mkdir()
    cp = str(classes)+os.pathsep+cp
    def compile_sources(sources):
        subprocess.run(['javac','-parameters','-proc:none','-nowarn','-cp',cp,
                        '-d',classes,*sources],check=True)
    compile_sources([HERE.parent/'organization/checks/Render.java'])
    batch = work/'visibility.json'
    batch.write_text(json.dumps(jobs))
    def render():
        r = subprocess.run(['java','-cp',cp,'Render',batch,work],
                           stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
        (work/'engine.log').write_text(r.stdout)
        check(r.returncode == 0,r.stdout[-2600:])
        files = [Path(s[7:]).read_bytes() for s in r.stdout.splitlines() if s.startswith('RESULT ')]
        check(len(files)==len(expected),'output count')
        return files
    blobs = render()
    check(blobs == render(),'reproduction')
    sources = []
    samples = {}
    for job,blob in zip(jobs,blobs):
        path = classes/job['target']
        path.parent.mkdir(parents=True,exist_ok=True)
        with path.open('xb') as out:
            out.write(blob)
        code = blob.decode()
        check('FeatureVisibilityService visibility' in code and
              'visibility.visibleKeys(APPLICATION_ID)' in code, 'missing injection or lookup')
        check(all(s not in code for s in ['web.api.admin', 'ExecutionContext', 'FeatureFlagService',
                                           'FeatureFlagDto', 'Repository']), 'dependency leak')
        sources.append(path)
        samples[path.name] = code
    compile_sources(sources+[HERE/'fixtures/FeatureVisibilityService.java', HERE/'VisibilityTest.java'])
    r = subprocess.run(['java','-cp',cp,'VisibilityTest'],stdout=subprocess.PIPE,
                       stderr=subprocess.STDOUT,text=True)
    (work/'visibility.log').write_text(r.stdout)
    check(r.returncode == 0,r.stdout[-2600:])
    record = dict(revision=data['revision'],snapshot=fingerprint(PM),results=r.stdout.splitlines()[-1],
                  rejected=7,passes=2,files=expected,samples=samples,
                  hashes=[hashlib.sha256(b).hexdigest() for b in blobs])
    (work/'evidence.json').write_text(json.dumps(record,indent=2,ensure_ascii=False)+'\n')
    print(record['results'], '7 rejected, 2 files reproduced')


if __name__ == '__main__':
    verify(Path(sys.argv[1]).resolve())
