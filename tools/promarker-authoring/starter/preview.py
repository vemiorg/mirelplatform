"""Review a single draft, request an HTTPS preview and compare text. Never execute results."""
import argparse
import base64
import hashlib
import http.client
import json
import os
import re
from pathlib import Path
import tempfile
import unicodedata
from urllib.parse import urlsplit

LIMIT = 1 << 20
API = "/apps/mste/authoring/preview"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def encode(data):
    return json.dumps(data, ensure_ascii=False, sort_keys=True, allow_nan=False).encode()


def unique(items):
    if len(items) != len(dict(items)):
        raise ValueError("duplicate key")
    return dict(items)


def safe(name, seen):
    canonical = unicodedata.normalize("NFKC", name).casefold()
    parts = canonical.split("/")
    if (canonical in seen or len(name) > 1024 or len(parts) > 64 or
            any(c in ":\\" or not c.isprintable() for c in canonical) or
            any(not p.strip() or p.startswith(".") or p.endswith((".", " ")) for p in parts)):
        raise ValueError("unsafe or duplicate path")
    seen.add(canonical)


def read_file(path, limit):
    if path.is_symlink() or not path.is_file():
        raise ValueError("expected a regular file")
    with path.open("rb") as src:
        data = src.read(limit + 1)
    if len(data) > limit:
        raise ValueError("size limit exceeded")
    return data


def snapshot(source, case, workbook=None, mapping=None, selector=None):
    if source.is_symlink() or not source.is_dir():
        raise ValueError("select a single draft directory")
    files, seen = {}, set()
    remaining = LIMIT

    def scan(folder):
        nonlocal remaining
        for child in folder.iterdir():
            name = child.relative_to(source).as_posix()
            safe(name, seen)
            if child.is_symlink():
                raise ValueError("links are not allowed")
            if child.is_dir() and (name == "files" or name.startswith("files/")):
                scan(child)
                continue
            settings = name in ("stencil-settings.yml", "schema.json")
            if len(files) >= 128 or not (settings or (name.startswith("files/") and name.endswith(".ftl"))):
                raise ValueError("only settings, schema.json and files/**/*.ftl are allowed")
            raw = read_file(child, min(65536, remaining) if settings else remaining)
            raw.decode("utf-8")
            remaining -= len(raw)
            files[name] = raw

    scan(source)
    if "stencil-settings.yml" not in files or not any(name.startswith("files/") for name in files):
        raise ValueError("incomplete draft")
    inputs = json.loads(read_file(case, 65536), object_pairs_hook=unique)
    if not isinstance(inputs, dict) or len(inputs) > 100:
        raise ValueError("expected a synthetic input object")
    if "schema.json" not in files and any(type(v) not in (str, bool, int, float) for v in inputs.values()):
        raise ValueError("nested inputs require schema.json")
    hashes = {k: digest(v) for k, v in files.items()}
    packet = dict(stencilSha256=digest(encode(hashes)), inputs=inputs,
                  files={k: base64.b64encode(v).decode() for k, v in files.items()})
    extra = {}
    if workbook is not None or mapping is not None or selector is not None:
        if ("schema.json" not in files or not workbook or not mapping or not isinstance(selector, dict)
                or not all(isinstance(v, str) and v.strip() for v in selector.values())):
            raise ValueError("Excel requires schema.json, --workbook, --mapping and --selector")
        if (workbook.suffix.lower() != ".xlsx" or ".." in workbook.parts
                or any(part.is_symlink() for part in workbook.parents)):
            raise ValueError("expected an explicit .xlsx file without links")
        content = read_file(workbook, 8 * LIMIT)
        if not content.startswith(b"PK\x03\x04"):
            raise ValueError("invalid workbook")
        packet["workbook"] = dict(mapping=mapping, selector=selector, sha256=digest(content),
                                  content=base64.b64encode(content).decode())
        extra["workbook"] = dict(name=workbook.name, bytes=len(content), mapping=mapping,
                                 selectorKeys=sorted(selector), sha256=digest(content))
    raw = encode(packet)
    if len(raw) > 14 * LIMIT:
        raise ValueError("request too large")
    return raw, dict(**extra, files=hashes, stencilSha256=packet["stencilSha256"],
                     inputKeys=sorted(inputs), inputsSha256=digest(encode(inputs)), requestSha256=digest(raw))


def endpoint(url):
    parsed = urlsplit(url)
    if (parsed.scheme != "https" or not parsed.hostname or parsed.username is not None or
            parsed.query or parsed.fragment or not parsed.path.endswith(API) or
            any(c.isspace() or c == "\\" for c in url)):
        raise ValueError("specify the trusted HTTPS preview endpoint")
    return parsed


def post(url, raw, submission=None):
    target = endpoint(url)
    token = os.environ.get("PROMARKER_AUTHOR_TOKEN")
    if not token:
        raise ValueError("PROMARKER_AUTHOR_TOKEN missing")
    connection = http.client.HTTPSConnection(target.hostname, target.port, timeout=25)
    try:
        headers = {"Content-Type": "application/json", "Accept": "application/json", "Authorization": "Bearer " + token}
        path = target.path
        if submission:
            path = path.removesuffix("/preview") + "/drafts"
            headers.update({"X-Tenant-ID": submission["tenant"], "X-ProMarker-Source": submission["source"],
                            "X-ProMarker-Serial": submission["serial"], "X-ProMarker-Request": submission["requestSha256"],
                            "X-ProMarker-Output": submission["outputSha256"]})
        connection.request("POST", path, raw, headers)
        response = connection.getresponse()
        data = response.read(8 * LIMIT + 1)
        if len(data) > 8 * LIMIT:
            raise ValueError("oversized response")
        if response.status != 200:
            code = ""
            if response.status == 422:
                failure = json.loads(data)
                errors = failure.get("errors")
                if errors and errors[0] in ("invalid_inputs", "unsupported_inputs", "invalid_draft", "unavailable"):
                    code = errors[0]
                    detail = failure.get("data") or {}
                    problems = detail.get("diagnostics") or detail.get("errors") or []
                    if problems and isinstance(problems[0], dict):
                        code += " " + json.dumps({k: problems[0][k][:160] for k in ("field", "code", "pointer", "cell")
                                                   if isinstance(problems[0].get(k), str)})
            raise ValueError(f"preview HTTP {response.status} {code}")
        return json.loads(data, object_pairs_hook=unique)["data"]
    finally:
        connection.close()


def verify(data, plan):
    if data["mode"] != "draft" or any(data[k] != plan[k] for k in ("stencilSha256", "requestSha256")):
        raise ValueError("wrong draft or inputs")
    outputs, seen = {}, set()
    remaining = LIMIT
    if not 1 <= len(data["outputs"]) <= 128:
        raise ValueError("unexpected output count")
    for path, text in data["outputs"].items():
        safe(path, seen)
        raw = text.encode("utf-8")
        remaining -= len(raw)
        if remaining < 0:
            raise ValueError("oversized output")
        outputs[path] = raw
    manifest = {item["path"]: item["sha256"] for item in data["files"]}
    if len(manifest) != len(data["files"]) or manifest != {k: digest(v) for k, v in outputs.items()}:
        raise ValueError("output hash mismatch")
    return outputs


def compare(outputs, expected, app):
    changes, conflicts = {}, []
    if expected:
        if not expected.is_dir() or expected.is_symlink():
            raise ValueError("expected a golden directory")
        golden = {}
        for path in expected.rglob("*"):
            if path.is_symlink():
                raise ValueError("golden contains a link")
            if path.is_file():
                golden[path.relative_to(expected).as_posix()] = digest(read_file(path, LIMIT))
        for name in sorted(outputs.keys() | golden.keys()):
            if name not in golden:
                changes[name] = "added"
            elif name not in outputs:
                changes[name] = "removed"
            elif digest(outputs[name]) != golden[name]:
                changes[name] = "modified"
    if app:
        if not app.is_dir():
            raise ValueError("expected application directory")
        for name in outputs:
            path = app
            for part in name.split("/"):
                path = path / part
                if path.is_symlink() or (path.exists() and not path.is_dir()):
                    conflicts.append(name)
                    break
            else:
                if path.exists():
                    conflicts.append(name)
    return dict(changes=changes if expected else None, collisions=conflicts if app else None)


def output_digest(outputs):
    return digest(encode({k: digest(v) for k, v in outputs.items()}))


def check_destination(tenant, source, serial):
    if not (re.fullmatch(r"[A-Za-z0-9_.-]{1,36}", tenant or "") and
            re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+@([0-9a-f]{40}|[0-9a-f]{64})", source or "")
            and len(source) <= 256 and re.fullmatch(r"[0-9]{6}[A-Z]", serial or "")):
        raise ValueError("review the source, tenant and final serial before submission")


def submission(plan, tenant, source, serial, request_hash, output_hash):
    check_destination(tenant, source, serial)
    if request_hash != plan["requestSha256"] or not re.fullmatch("[a-f0-9]{64}", output_hash or ""):
        raise ValueError("review the request and output before submission")
    return dict(tenant=tenant, source=source, serial=serial, requestSha256=request_hash,
                outputSha256=output_hash, stencilSha256=plan["stencilSha256"])


def submit(url, raw, proposal):
    receipt = post(url, raw, proposal)
    if receipt.get("mode") != "submitted" or not proposal.items() <= receipt.items():
        raise ValueError("submission receipt mismatch")
    return {key: receipt[key] for key in (*proposal, "mode", "id", "replayed")}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("case", type=Path)
    parser.add_argument("--workbook", type=Path, help="explicit .xlsx to send in full")
    parser.add_argument("--mapping", help="declared upload mapping")
    parser.add_argument("--selector", help="JSON object with the selected keys")
    parser.add_argument("--expected", type=Path)
    parser.add_argument("--app", type=Path)
    parser.add_argument("--confirm", help="send only the reviewed plan hash to the reviewed endpoint")
    parser.add_argument("--submit", action="store_true", help="revalidate and record an unpublished draft")
    parser.add_argument("--tenant")
    parser.add_argument("--source-ref", help="owner/repository@full-commit")
    parser.add_argument("--serial")
    parser.add_argument("--reviewed-request")
    parser.add_argument("--reviewed-output")
    args = parser.parse_args()
    url = os.environ.get("PROMARKER_AUTHOR_URL", "")
    if url:
        endpoint(url)
    selector = json.loads(args.selector, object_pairs_hook=unique) if args.selector is not None else None
    raw, plan = snapshot(args.source, args.case, args.workbook, args.mapping, selector)
    plan["endpoint"] = url or None
    fields = (args.tenant, args.source_ref, args.serial, args.reviewed_request, args.reviewed_output)
    if args.submit:
        plan["submission"] = submission(plan, *fields)
        plan["endpoint"] = url.removesuffix("/preview") + "/drafts" if url else None
    elif any(fields):
        raise ValueError("submission metadata requires --submit")
    plan["confirm"] = digest(encode(plan))
    if not args.confirm:
        print(json.dumps(plan, ensure_ascii=False, indent=2))
        return
    if not url or args.confirm != plan["confirm"]:
        raise ValueError("endpoint or draft changed, review a new plan")
    if args.submit:
        print(json.dumps(submit(url, raw, plan["submission"]), ensure_ascii=False, indent=2))
        return
    data = post(url, raw)
    outputs = verify(data, plan)
    report = compare(outputs, args.expected, args.app)
    root = Path(tempfile.mkdtemp(prefix="promarker-draft-"))
    for name, content in outputs.items():
        dest = root / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        with dest.open("xb") as target:
            target.write(content)
    print(json.dumps(dict(report, directory=str(root), requestSha256=plan["requestSha256"],
                          serial=data.get("serial"), outputSha256=output_digest(outputs), count=len(outputs)), ensure_ascii=False, indent=2))
    if report["changes"] or report["collisions"]:
        raise SystemExit(1)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, AttributeError, http.client.HTTPException) as exc:
        raise SystemExit(f"preview stopped: {exc}") from None
