"""Only for a new, disposable Git archive. Does not write in the project tree."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

HERE = Path(__file__).resolve().parent
PM = HERE.parents[2]
ROOT = PM.parent
sys.path.insert(0, str(PM/'report'))
from additions import check, indexed, contracts, collisions, WEB, TEST, period_lookup
from build import git, scan, unique
from domain import STENCILS, domain_trial, PREFIX
from trial_report import fingerprint


def read(p):
    return json.loads(p.read_text(), object_pairs_hook=unique)


def plan(run, owners, ops, tree, occupied):
    ids = run["ids"]
    parts = run["parts"]
    check(ids and len(set(ids)) == len(ids) and set(ids) <= ops.keys(), "selection")
    check(parts in (["test"], ["api"], ["api", "test"]), "parts")
    check(run["access"] == "isolated", "access")
    groups, routes, methods = {}, set(), set()
    for key in ids:
        row = ops[key]
        name = row["owner"]
        check(name in owners and re.fullmatch("[A-Z][A-Za-z0-9]{0,63}", name), "owner")
        route = owners[name]["base"] + row["suffix"]
        canonical = re.sub(r"\{[^}]+\}", "{}", route)
        check(canonical not in routes and (name, row["action"]) not in methods, "duplicate endpoint")
        routes.add(canonical)
        methods.add((name, row["action"]))
        check(key.endswith(".list") or key == "company.period", "unsupported")
        if key == "company.period":
            check(row == dict(id=key, owner="OrganizationSettings", argument="organizationId",
                              type="CompanySettings", action="getCompanySettingsByPeriod",
                              method="findByOrganizationIdAndPeriodCode", suffix="/company/period"),
                  "period binding")
            check("api" in parts, "period unavailable")
        groups.setdefault(name, []).append(row)
    jobs = []
    for name, rows in groups.items():
        services = list(dict.fromkeys(row["type"] for row in rows))
        if "api" not in parts:
            # A test for one operation still needs the other constructor dependencies.
            code = tree[WEB+name+'Controller.java'].decode()
            params = re.findall(r'private final (\w+)Service \w+;', code)
            check(set(services) <= set(params), "constructor")
            services = params
        kinds = {r["id"].split(".")[1] for r in rows}
        scope = next(iter(kinds)).title() if len(kinds) == 1 else "Read"
        spec = dict(base=owners[name]["base"], services=services, ops=rows)
        for part in parts:
            target = (WEB+name+"Controller.java" if part == "api"
                      else TEST+name+"Controller"+scope+"Test.java")
            job = dict(stencilCanonicalName=PREFIX+STENCILS[part],
                       serialNo="261219A", controllerName=name, target=target,
                       contract=json.dumps(spec, ensure_ascii=False))
            if part == "test":
                job["scope"] = scope
            jobs.append(job)
    issues = collisions(occupied, [j["target"] for j in jobs])
    check(not issues, issues)
    return jobs


def run_trial(work):
    proposal = read(PM/'patterns/feature-addition/proposal.json')
    proposal['revision'] = (work/'source-revision').read_text().strip()
    _, tree = scan(proposal)
    owners, ops = contracts(proposal, tree)
    period_lookup(tree)
    data = read(HERE/'inputs/selections.json')
    check(data["serial"] == "261219A", "serial")
    ops = indexed(list(ops.values()) + data["extra"])
    runs = indexed(data["runs"])
    expected = read(HERE/'expected/files.json')
    check(runs.keys() == expected.keys(), "scenario coverage")
    cp = (work/'runtime.txt').read_text().strip()
    common = work/'drivers'
    common.mkdir()
    checks = HERE/'checks'

    results = {}
    def compile_java(target, sources):
        subprocess.run(["javac","-parameters","-proc:none","-nowarn","-d",target,
                        "-cp",str(common)+os.pathsep+cp,*sources], check=True)

    def test(target, count, classes, failure=None):
        result = subprocess.run(["java","-cp",os.pathsep.join([str(target),str(common),cp]),
            "RunTests",str(count),*classes], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        (target/'junit.log').write_text(result.stdout)
        if failure:
            check(result.returncode == 1 and failure in result.stdout, result.stdout[-2300:])
        else:
            check(result.returncode == 0, result.stdout[-2300:])
        results[target.name] = result.stdout.splitlines()[-1]
        print(target.name, result.stdout.splitlines()[-1], failure or "", flush=True)

    compile_java(common, sorted(checks.glob("*.java")))
    test(common, 9, ["BaselineTest"])
    for stencil in STENCILS.values():
        path = PREFIX.lstrip("/") + stencil
        shutil.copytree(PM/"stencils"/path, work/"standard"/path)
    cases = {}
    for name, run in runs.items():
        # Generated controllers live only in isolated test classpaths. Never overlay a checkout.
        occupied = tree if "api" not in run["parts"] else set()
        jobs = plan(run, owners, ops, tree, occupied)
        paths = []
        for item in expected[name]:
            kind, stem = item.split("/")
            paths.append((WEB if kind == "main" else TEST) + stem + ".java")
        check([j["target"] for j in jobs] == paths, "unexpected files")
        cases[name] = jobs

    def render(batch):
        jobfile = work/'batch.json'
        jobfile.write_text(json.dumps(batch, ensure_ascii=False))
        result = subprocess.run(["java","-cp",str(common)+os.pathsep+cp,"Render",jobfile,work],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        with (work/'engine.log').open('a') as f:
            f.write(result.stdout)
        check(result.returncode == 0, result.stdout[-2500:])
        results = [Path(s[7:]).read_bytes() for s in result.stdout.splitlines() if s.startswith("RESULT ")]
        check(len(results) == len(batch), "output count")
        return results

    jobs = [job for group in cases.values() for job in group]
    first = render(jobs)
    check(first == render(jobs), "non-deterministic generation")
    blobs = iter(first)
    for name, group in cases.items():
        out = work/name
        files, classes = [], []
        for job in group:
            dest = out/job["target"]
            dest.parent.mkdir(parents=True, exist_ok=True)
            with dest.open("xb") as f:
                f.write(next(blobs))
            files.append(dest)
            if dest.stem.endswith("Test"):
                classes.append(dest.stem)
        compile_java(out, files)
        test(out, runs[name]["tests"], classes)
    mutations(work, compile_java, test)
    rejects(runs, owners, ops, tree)
    domain = domain_trial(work, HERE, tree, ops, owners, plan, render, compile_java, test)
    sample = work/'combined'
    record = dict(domain=domain, revision=proposal["revision"], snapshot=fingerprint(PM), results=results,
        runs={name:[j["target"] for j in batch] for name,batch in cases.items()},
        samples={p.name:p.read_text() for p in sorted(sample.rglob("*.java"))},
        outputs=[hashlib.sha256(blob).hexdigest() for blob in first], passes=2, rejected=7)
    (work/"evidence.json").write_text(json.dumps(record, indent=2, ensure_ascii=False)+"\n")
    print("Verified", len(jobs), "outputs twice at", proposal["revision"])


def mutations(work, compile_java, test):
    src = work/'pair'/WEB/'OrganizationSettingsController.java'
    before = "return companySettingsService.findByOrganizationId(organizationId);"
    for key, replacement, reason in [
            ("wrongId", 'return companySettingsService.findByOrganizationId("org-99");', "Argument(s) are different"),
            ("wrongValue", 'var rows = companySettingsService.findByOrganizationId(organizationId);'
                           ' if (rows.size() > 1) rows.get(1).setCurrencyCode("JPY"); return rows;',
             'JSON path "$[1].currencyCode"')]:
        out = work/key
        out.mkdir()
        copy = out/src.name
        check(src.read_text().count(before) == 1, "mutation site")
        copy.write_text(src.read_text().replace(before, replacement))
        compile_java(out, [copy, work/'pair'/TEST/'OrganizationSettingsControllerListTest.java'])
        test(out, 4, ["OrganizationSettingsControllerListTest"], reason)


def rejects(runs, owners, ops, tree):
    case = runs["pair"]
    for override, occupied, reason in [
        ({"ids":[]}, set(), "selection"), ({"ids":["unknown"]}, set(), "selection"),
        ({"ids":["company.list"]*2}, set(), "selection"), ({"access":"pending"}, set(), "access"),
        ({}, tree, "既存パス"), ({}, {TEST+"organizationsETTINGSControllerListTest.java"}, "既存パス"),
        ({"ids":["company.period"],"parts":["test"]}, tree, "period unavailable")]:
        try:
            plan(dict(case, **override), owners, ops, tree, occupied)
        except ValueError as e:
            check(reason in str(e), str(e))
        else:
            raise AssertionError(reason)
    print("Rejected 7 invalid or conflicting plans")


if __name__ == "__main__":
    run_trial(Path(sys.argv[1]).resolve())
