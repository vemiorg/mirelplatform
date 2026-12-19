"""Compose independent read projections against the fixed organization model."""
import hashlib
import json
from pathlib import Path
import re

from additions import DOMAIN, WEB, TEST, check, collisions, indexed
from build import unique

PREFIX = "/mirel/java-foundation/"
STENCILS = dict(api="organization-controller", test="organization-http-test",
                service="organization-service", repository="organization-repository",
                dto="organization-dto")


def projection(tree, resource):
    entity = resource["id"]
    check(entity in ("CompanySettings", "OrganizationSettings"), "entity")
    model = tree[DOMAIN+"model/"+entity+".java"].decode()
    dto = tree[DOMAIN+"dto/"+entity+"Dto.java"].decode()
    pattern = r"private (String|Boolean|Integer|Map<String, Object>) (\w+)\s*[;=]"
    types = {field: kind for kind, field in re.findall(pattern, model)}
    public = {field: kind for kind, field in re.findall(pattern, dto)}
    names = resource["fields"]
    check(names and len(set(names)) == len(names), "duplicate or empty fields")
    check(all(name in public and types.get(name) == public[name] for name in names), "projection")
    return [dict(name=name, type=types[name]) for name in names]


def compose(case, resources, tree, ops, owners, plan):
    ids, parts = case["ids"], case["parts"]
    check(ids and len(set(ids)) == len(ids) and set(ids) <= ops.keys(), "operation")
    check(parts and len(set(parts)) == len(parts) and set(parts) <= STENCILS.keys(), "parts")
    groups = {}
    for key in ids:
        entity = ops[key]["type"]
        check(entity in resources, "unsupported resource")
        groups.setdefault(entity, []).append(key)
    jobs = []
    for entity, keys in groups.items():
        fields = projection(tree, resources[entity])
        stem = entity+"Read"
        spec = dict(entity=entity, fields=fields, list=any(k.endswith(".list") for k in keys),
                    period=any(k.endswith(".period") for k in keys))
        for dep in ("dto","repository"):
            spec[dep] = stem if dep in parts else entity
            if dep not in parts and "service" in parts:
                path = DOMAIN+dep+"/"+entity+dep.title()+".java"
                check(path in tree, "missing dependency")
                if dep == "repository":
                    check(all(ops[k]["method"]+"(" in tree[path].decode() for k in keys), "missing query")
        for part in ("dto","repository","service"):
            if part in parts:
                target = DOMAIN+part+"/"+stem+part.title()+".java"
                jobs.append(dict(stencilCanonicalName=PREFIX+STENCILS[part], serialNo="261219A",
                                 stem=stem, contract=json.dumps(spec), target=target))
    if "api" in parts or "test" in parts:
        check(set(parts) == set(STENCILS), "incomplete chain")
        # Keep the original route and argument checks. Only the generated Java types differ.
        source = plan(dict(ids=ids, parts=["api","test"], access="isolated"), owners, ops, tree, set())
        for job in source:
            spec = json.loads(job["contract"])
            spec["services"] = [s+"Read" for s in spec["services"]]
            for op in spec["ops"]:
                op["type"] += "Read"
            job["contract"] = json.dumps(spec)
            name = job["controllerName"]
            job["controllerName"] = name+"Query"
            job["target"] = job["target"].replace(name+"Controller",name+"QueryController")
            jobs.append(job)
    issue = collisions(tree, [job["target"] for job in jobs])
    check(not issue, issue)
    return jobs


def domain_trial(work, here, tree, ops, owners, plan, render, compile_java, test):
    inputs = json.loads((here/"inputs/domain.json").read_text(), object_pairs_hook=unique)
    expected = json.loads((here/"expected/domain.json").read_text(), object_pairs_hook=unique)
    resources = indexed(inputs["resources"])
    cases = indexed(inputs["runs"])
    check(cases.keys() == expected.keys(), "domain coverage")
    cases_jobs = {}
    for key, case in cases.items():
        jobs = compose(case, resources, tree, ops, owners, plan)
        check([Path(job["target"]).stem for job in jobs] == expected[key], "class set "+key)
        cases_jobs[key] = jobs
    for fields, reason in [(["deleteFlag"],"projection"), (["id","id"],"duplicate"),
                           (["unknown"],"projection"), ([], "empty")]:
        try:
            projection(tree, dict(id="CompanySettings", fields=fields))
        except ValueError as e:
            check(reason in str(e), str(e))
        else:
            raise AssertionError(reason)
    try:
        compose(dict(ids=["membership.list"],parts=["service"]), resources, tree, ops, owners, plan)
    except ValueError as e:
        check("unsupported resource" in str(e), str(e))
    else:
        raise AssertionError("membership is not a settings projection")
    jobs = [job for batch in cases_jobs.values() for job in batch]
    blobs = render(jobs)
    check(blobs == render(jobs), "domain generation changed")
    records = {}
    it = iter(blobs)
    for key, batch in cases_jobs.items():
        out = work/key
        files = []
        for job in batch:
            path = out/job["target"]
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("xb") as f:
                f.write(next(it))
            files.append(path)
        records[key] = {p.relative_to(out).as_posix():hashlib.sha256(p.read_bytes()).hexdigest() for p in files}
        if key == "chain":
            files.append(here/"integration/SettingsChainTest.java")
        if key == "service":
            files.append(here/"integration/ExistingTypesTest.java")
        compile_java(out, files)
        if key == "chain":
            test(out, 13, ["OrganizationSettingsQueryControllerReadTest","SettingsChainTest"])
        elif key == "service":
            test(out, 2, ["ExistingTypesTest"])
    print("Verified",len(jobs),"domain outputs twice; 5 rejected inputs")
    return dict(files=records, rejected=5, samples={p.name:p.read_text() for p in
        sorted((work/"chain"/DOMAIN).rglob("CompanySettingsRead*.java"))})
