"""Read-only preflight. All CLI runs use disposable directories, no real project apply."""
from pathlib import Path
from tempfile import TemporaryDirectory
import hashlib
import json
import re
import subprocess
import sys
import zipfile

HERE = Path(__file__).resolve().parent
PM = HERE.parents[1]
GIT = PM.parent
WORKSPACE = 'tools/promarker-workspace/'
MASTER = '427b6572b8cae691c61f4c9fdb15e9771f198002'
P2 = 'ea4036ace05cfb03c07faebfca0b5478783fbcb5'
PR85 = '4158a300b812003121c4e3a15a657702018e04bd'
ROOT = 'backend/src/main/java/jp/vemi/mirel/foundation/web/api/'
ORG = ROOT+'organization/OrganizationSettingsController.java'
TEST = ORG.replace('/main/', '/test/').replace('.java','ReadTest.java')
HELPER = TEST.rsplit('/',1)[0]+'/ReadContract.java'
FLAG = ROOT+'admin/service/FeatureFlagService.java'


def check(condition, reason):
    if not condition:
        raise ValueError(reason)


def git(*args):
    return subprocess.check_output(['git','-C',GIT,*args])


def source(rev, path):
    return git('show',rev+':'+path)


def snapshot(root):
    return {p.relative_to(root).as_posix():hashlib.sha256(p.read_bytes()).hexdigest()
            for p in root.rglob('*') if p.is_file()}


def paths(java):
    # Only the single-line annotations used by the two fixed snapshots.
    base = re.findall(r'@RequestMapping\("([^"]+)"\)', java)
    check(len(base) == 1, 'base path')
    routes = re.findall(r'^\s*@(Get|Post|Put|Delete|Patch)Mapping(?:\("([^"]*)"\))?[ \t]*$', java, re.M)
    check(len(routes) == len(re.findall(r'@\w+Mapping',java))-1, 'unhandled mapping')
    return base[0], {verb.upper()+' '+(suffix or '/') for verb,suffix in routes}


def compare(cli, target, proposed, case):
    with TemporaryDirectory() as temp:
        folder = Path(temp)
        root = folder/'tree'
        root.mkdir()
        for name, body in target.items():
            dest = root/name
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(body)
        with zipfile.ZipFile(folder/'fixture.zip','w') as z:
            for name,body in proposed.items():
                z.writestr('generated/'+name,body)
        (folder/'inputs.json').write_text('{}')
        before = snapshot(root)
        # Synthetic archive metadata, deliberately no --source or apply receipt.
        cmd = [sys.executable,'-I','-B',str(cli),'plan','fixture.zip','--root','tree',
               '--inputs','inputs.json','--id','/inspection/'+case,'--serial','probe',
               '--digest',hashlib.sha256(case.encode()).hexdigest()]
        r = subprocess.run(cmd,cwd=folder,text=True,capture_output=True)
        info = json.loads(r.stdout)
        check(before == snapshot(root), 'plan modified target')
        actions = {f['path']:f['action'] for f in info['files']}
        check(set(proposed)==set(actions) and r.returncode == int('conflict' in actions.values()),case)
        return {Path(p).name:action for p,action in actions.items()}


def probe():
    saved = json.loads((PM/'tests/mirel/organization/evidence.json').read_text())
    samples = saved['samples']
    proposed = {p:samples[Path(p).name].encode() for p in (ORG,TEST)}
    for p, content in proposed.items():
        idx = saved['runs']['combined'].index(p)
        check(hashlib.sha256(content).hexdigest()==saved['outputs'][-4+idx],p)
    baseline = source(MASTER, ORG)
    base, existing = paths(baseline.decode())
    generated_base, generated = paths(proposed[ORG].decode())
    check(base==generated_base and len(existing)==7 and len(generated)==3,'inconsistent scope')
    check(generated-existing == {'GET /company/period'} and len(existing-generated)==5,'unexpected delta')
    check(b'ReadContract.' in proposed[TEST], 'helper dependency')
    old = source(PR85+'^1',FLAG)
    new = source(PR85,FLAG)
    check(old!=new,'historical edit')
    report = dict(source=saved['revision'], master=MASTER, candidate=P2, history=PR85,
                  base=base, shared=sorted(existing&generated), lost=sorted(existing-generated),
                  added=sorted(generated-existing), plans={})
    with TemporaryDirectory() as scratch:
        for version in (MASTER,P2):
            tree = set(git('ls-tree','-r','--name-only',version).decode().splitlines())
            check(source(version,ORG)==baseline and TEST not in tree and HELPER not in tree,'new baseline')
            tool = Path(scratch)/version
            tool.mkdir()
            for name in sorted(tree):
                if name.startswith(WORKSPACE) and name.endswith('.py'):
                    path = tool/name[len(WORKSPACE):]
                    path.parent.mkdir(parents=True,exist_ok=True)
                    path.write_bytes(source(version,name))
            cli = tool/'workspace.py'
            result = {
                'handwritten':compare(cli,{ORG:baseline},proposed,'handwritten'),
                'newTest':compare(cli,{ORG:baseline},{TEST:proposed[TEST]},'new-test'),
                'identical':compare(cli,proposed,proposed,'same'),
                'historical':compare(cli,{FLAG:old},{FLAG:new},'history'),
            }
            check(list(sorted(result['handwritten'].values())) == ['conflict','create']
                  and list(result['newTest'].values())==['create']
                  and set(result['identical'].values())=={'unchanged'}
                  and list(result['historical'].values())==['conflict'],'unexpected plan')
            help_text = subprocess.check_output([sys.executable,'-I','-B',str(cli),'--help'],text=True)
            result['upgrade'] = 'upgrade' in help_text and 'undo' in help_text
            check(result['upgrade'] == (version == P2), 'upgrade support')
            if result['upgrade']:
                # Product regression tests create their own synthetic files in temporary folders.
                tests = subprocess.run([sys.executable,'-B','-m','unittest','-v','test_update'],
                                       cwd=tool,capture_output=True,text=True)
                check(tests.returncode==0,tests.stderr[-1000:])
                names = re.findall(r'^(test_\w+) .* \.\.\. ok$',tests.stderr,re.M)
                check(len(names)==9,'update test suite changed')
                result['updateTests'] = sorted(names)
            report['plans'][version[:8]] = result
    return report


if __name__ == '__main__':
    result = probe()
    if sys.argv[1:] == ['--check']:
        check(json.loads((HERE/'evidence.json').read_text())==result,'gate evidence drift')
        print('8 plan probes, 9 upgrade tests, 7 existing routes checked')
    else:
        print(json.dumps(result,indent=2))
