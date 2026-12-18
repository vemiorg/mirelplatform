"""ProMarker JSON client. Configuration comes only from the host environment."""
import http.client
import json
import os
from pathlib import Path
import re
import sys
import tempfile
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlsplit
from urllib.request import build_opener, HTTPRedirectHandler, Request
import zipfile
import zlib

if __name__ == "__main__" and sys.flags.isolated:
    sys.path.insert(0, str(Path(__file__).resolve().parent))
import workspace

COMMANDS = ("search", "describe", "validate", "generate")
BASE = "apps/mste/"
RESERVED = {"stencilCanonicalName", "serialNo", "stencilCategory", "stencilCategoy",
            "selectFirstIfWildcard", "generator"}


class Failure(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def check_request(command, args):
    if command not in COMMANDS or not isinstance(args, dict):
        raise Failure(2, "Expected search, describe, validate or generate and a JSON object")
    if command == "search":
        if set(args) - {"query"} or not isinstance(args.get("query", ""), str):
            raise Failure(2, "Expected optional query string")
        return
    keys = {"id", "serial"}
    if command != "describe":
        keys.add("inputs")
    sid, serial = args.get("id"), args.get("serial")
    inputs = args.get("inputs", {})
    if (set(args) - keys or not isinstance(sid, str) or not sid.startswith("/")
            or any(p in ("", ".", "..") for p in sid[1:].split("/"))
            or any(c in sid for c in "*?\\#%\0")
            or not isinstance(serial, str) or not re.fullmatch("[0-9]{6}[A-Z]+", serial)
            or not isinstance(inputs, dict) or RESERVED.intersection(inputs)):
        raise Failure(2, "Expected canonical id, pinned serial and optional inputs without reserved keys")
    json.dumps(inputs, allow_nan=False)


class Client:
    def __init__(self):
        self.base = os.getenv("PROMARKER_URL", "").rstrip("/") + "/"
        self.token = os.getenv("PROMARKER_TOKEN", "").strip()
        url = urlsplit(self.base)
        local = url.hostname in ("localhost", "127.0.0.1", "::1")
        if (not self.token or not url.hostname or url.username is not None or url.query
                or url.fragment or not (url.scheme == "https" or local and url.scheme == "http")):
            raise Failure(2, "Set PROMARKER_TOKEN and an HTTPS PROMARKER_URL (HTTP only on loopback)")
        self.opener = build_opener(NoRedirect)

    def request(self, endpoint, content=None, binary=False):
        body = None if content is None else json.dumps({"content": content}).encode()
        req = Request(self.base + endpoint, data=body, headers={
            "Authorization": "Bearer " + self.token, "Content-Type": "application/json",
            "Accept": "*/*" if binary else "application/json"})
        try:
            with self.opener.open(req, timeout=30) as res:
                raw = res.read(workspace.LIMIT + 1)
        except HTTPError as exc:
            code = 3 if exc.code in (401, 403) else 1 if exc.code in (400, 404, 422) else 4
            raise Failure(code, f"HTTP {exc.code}") from exc
        except (URLError, OSError, http.client.HTTPException) as exc:
            raise Failure(4, "ProMarker connection failed") from exc
        if len(raw) > workspace.LIMIT:
            raise Failure(4, "Response exceeds 32 MiB")
        if binary and raw.startswith(b"PK"):
            return raw
        try:
            response = json.loads(raw)
        except (ValueError, UnicodeError) as exc:
            raise Failure(4, "Expected a ProMarker response") from exc
        if not isinstance(response, dict):
            raise Failure(4, "Malformed response")
        if response.get("errors"):
            message = " | ".join(map(str, response["errors"]))
            raise Failure(1, message.replace(self.token, "[redacted]")[:1000])
        if binary or not isinstance(response.get("data"), dict):
            raise Failure(4, "Expected ZIP" if binary else "Missing response data")
        return response["data"]

    def catalog(self, query):
        entries = self.request(BASE + "editor/list")["stencils"]
        return [entry for entry in entries if any(query.casefold() in str(entry.get(key, "")).casefold()
                for key in ("id", "name", "description", "categoryName"))]

    def describe(self, sid, serial):
        item = next((s for s in self.catalog("") if s["id"] == sid), None)
        if item is None:
            raise Failure(1, "Stencil not found")
        model = self.request(BASE + "api/suggest", {
            "stencilCategory": item["categoryId"], "stencilCanonicalName": sid,
            "serialNo": serial, "selectFirstIfWildcard": False})["model"]
        if model["fltStrSerialNo"]["selected"] != serial or model["fltStrStencilCd"]["selected"] != sid:
            raise Failure(1, "Requested revision not selected")
        return {"id": sid, "serial": serial, "inputs": model["params"]["childs"],
                "serials": [s["value"] for s in model["fltStrSerialNo"]["items"]]}

    def fingerprint(self, sid, serial):
        files = self.request(BASE + "editor" + quote(sid, safe="/") + "/" + serial)["files"]
        hashes = {f["path"]: workspace.digest(f["content"].encode()) for f in files}
        if len(hashes) != len(files) or "stencil-settings.yml" not in hashes:
            raise Failure(4, "Incomplete revision")
        return workspace.digest(workspace.encode(hashes))

    def execute(self, command, args):
        if command == "search":
            return {"stencils": self.catalog(args.get("query", ""))}
        sid, serial = args["id"], args["serial"]
        contract = self.describe(sid, serial)
        if command == "describe":
            return contract
        inputs = args.get("inputs", {})
        if set(inputs) - {f["id"] for f in contract["inputs"]}:
            raise Failure(1, "Unknown input; inspect describe")
        values = dict(inputs, stencilCanonicalName=sid, serialNo=serial)
        if command == "validate":
            result = self.request(BASE + "api/validate", values)
            if result.get("valid") is not True:
                raise Failure(1, "Validation failed")
            return {"id": sid, "serial": serial, "valid": True}
        output = Path(os.getenv("PROMARKER_OUTPUT", ""))
        if not output.is_absolute() or not output.is_dir():
            raise Failure(2, "Set PROMARKER_OUTPUT to an existing absolute directory")
        fingerprint = self.fingerprint(sid, serial)
        files = self.request(BASE + "api/generate", values)["files"]
        if len(files) != 1 or not isinstance(files[0], dict) or len(files[0]) != 1:
            raise Failure(4, "Expected a single generated archive")
        file_id = next(iter(files[0]))
        raw = self.request("commons/download", [{"fileId": file_id}], binary=True)
        try:
            outputs = workspace.unpack(raw)
        except (ValueError, OSError, RuntimeError, zipfile.BadZipFile, zlib.error) as exc:
            raise Failure(4, "Invalid or unsupported generation ZIP") from exc
        if fingerprint != self.fingerprint(sid, serial):
            raise Failure(1, "Revision changed during generation")
        with tempfile.NamedTemporaryFile(dir=output, prefix="promarker-", suffix=".zip", delete=False) as f:
            path = Path(f.name)
            try:
                f.write(raw)
                f.flush()
            except OSError:
                path.unlink(missing_ok=True)
                raise
        return {"id": sid, "serial": serial, "stencilSha256": fingerprint,
                "archive": str(path), "archiveSha256": workspace.digest(raw),
                "files": [{"path": k, "sha256": workspace.digest(v)} for k, v in outputs.items()]}


def failure(code, message):
    return {"version": 1, "ok": False, "exitCode": code, "error": message}


def call(command, args):
    try:
        check_request(command, args)
        data = Client().execute(command, args)
        return {"version": 1, "ok": True, "exitCode": 0, "data": data}
    except Failure as exc:
        return failure(exc.code, str(exc))
    except (TypeError, KeyError, IndexError, AttributeError):
        return failure(4, "Unexpected API response")
    except OSError:
        return failure(5, "Cannot save generated archive")
    except (ValueError, UnicodeError):
        return failure(2, "Invalid request or configuration")


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError
        result = call(sys.argv[1], json.load(sys.stdin))
    except (ValueError, RecursionError):
        result = failure(2, "Usage: promarker.py search|describe|validate|generate < request.json")
    print(json.dumps(result, ensure_ascii=False))
    sys.exit(result["exitCode"])
