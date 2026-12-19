"""ProMarker CLI for the shared MCP endpoint. JSON request on stdin, JSON result on stdout."""
import asyncio
import base64
from pathlib import Path
import ssl
import subprocess
import tempfile
import re
import json
import os
import sys
from urllib.parse import urlsplit

import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client
from mcp.shared.exceptions import McpError


sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "promarker-workspace"))
import workspace
sys.path.insert(0, str(Path(__file__).resolve().parent))
from domain.profile import profile_request


def save_archive(data, args, directory):
    try:
        if data["id"] != args["id"] or data["serial"] != args["serial"]:
            raise ValueError
        if not re.fullmatch("[0-9a-f]{64}", data["stencilSha256"]) or len(data["archiveBase64"]) > 2000000:
            raise ValueError
        if "pin" in args and (data.get("pin") != args["pin"] or args.get("previewFiles") != data["files"]):
            raise ValueError
        raw = base64.b64decode(data["archiveBase64"], validate=True)
        if data["archiveSha256"] != workspace.digest(raw):
            raise ValueError
        outputs = workspace.unpack(raw)
        files = [{"path": k, "sha256": workspace.digest(v)} for k, v in outputs.items()]
        if files != sorted(data["files"], key=lambda f: f["path"]):
            raise ValueError
    except Exception:
        return failure(4, "Invalid generation archive")
    path = None
    try:
        with tempfile.NamedTemporaryFile(dir=directory, prefix="promarker-", suffix=".zip", delete=False) as stream:
            path = Path(stream.name)
            stream.write(raw)
    except OSError:
        if path:
            path.unlink(missing_ok=True)
        return failure(5, "Cannot write generation archive")
    return {"version": 1, "ok": True, "exitCode": 0,
            "data": {"id": data["id"], "serial": data["serial"], "archive": str(path),
                     "archiveSha256": data["archiveSha256"], "stencilSha256": data["stencilSha256"], "files": files}}


def failure(code, message):
    return {"version": 1, "ok": False, "exitCode": code, "error": message}


def unique_keys(pairs):
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError
    return obj


def read_workbook(filename):
    # The path is an explicit local CLI argument, never a tool argument or a value from stdin.
    path = Path(filename)
    if path.is_absolute() or ".." in path.parts or path.suffix.lower() != ".xlsx":
        raise ValueError
    if any(part.is_symlink() for part in (path, *path.parents)) or not path.is_file():
        raise ValueError
    with path.open("rb") as stream:
        raw = stream.read(8 * 1024 * 1024 + 1)
    if len(raw) > 8 * 1024 * 1024 or not raw.startswith(b"PK\x03\x04"):
        raise ValueError
    try:
        status = subprocess.run(["git", "--literal-pathspecs", "status", "--porcelain", "--", str(path)],
                                capture_output=True, timeout=5)
        if status.returncode == 0 and status.stdout:
            print("Uploading working-tree content with local changes", file=sys.stderr)
    except (OSError, subprocess.TimeoutExpired):
        pass
    return raw


def rejected(data):
    reason = data.get("error")
    if reason not in ("invalid_inputs", "unsupported_inputs"):
        return failure(1, "Tool result unavailable")
    result = failure(1, reason)
    if isinstance(data.get("errors"), list):
        result["errors"] = [
            {key: item[key] for key in ("code", "field") if isinstance(item.get(key), str)}
            for item in data["errors"][:100] if isinstance(item, dict)
        ]
    if isinstance(data.get("diagnostics"), list):
        result["diagnostics"] = [
            {key: item[key] for key in ("code", "pointer", "cell") if isinstance(item.get(key), str)}
            for item in data["diagnostics"][:50] if isinstance(item, dict)
        ]
    return result


async def upload(client, url, args, raw):
    if not url.endswith("/mcp") or set(args) != {"id","serial","pin","mapping"}:
        raise ValueError
    digest = workspace.digest(raw)
    metadata = base64.urlsafe_b64encode(json.dumps(args).encode()).decode()
    response = await client.post(url[:-4] + "/apps/mste/api/structured/uploads", content=raw, headers={
        "Content-Type": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "X-Content-SHA256": digest, "X-ProMarker-Input": metadata,
    })
    if response.status_code == 422:
        return rejected(response.json()["data"])
    response.raise_for_status()
    data = response.json()
    if data.get("sha256") != digest or not re.fullmatch("[0-9a-f-]{36}", data.get("uploadId","")):
        return failure(4, "Invalid upload receipt")
    return {"version": 1, "ok": True, "exitCode": 0,
            "data": {key: data[key] for key in ("uploadId","sha256","expiresIn")}}


async def invoke(url, token, command, args, raw=None):
    headers = {"Authorization": "Bearer " + token}
    async with httpx.AsyncClient(headers=headers, verify=ssl.create_default_context(), trust_env=False, follow_redirects=False) as client:
        if command == "upload":
            return await upload(client, url, args, raw)
        if command == "generate" and "pin" in args:
            if not isinstance(args.get("previewFiles"), list):
                return failure(2, "Structured generation requires previewFiles from preview")
            args = {k:v for k,v in args.items() if k != "previewFiles"}
        async with streamable_http_client(url, http_client=client, terminate_on_close=False) as (rx, tx, _):
            async with ClientSession(rx, tx) as session:
                await session.initialize()
                result = await session.call_tool("promarker_" + command, args)
                if result.isError:
                    return rejected(result.structuredContent or {})
                if not isinstance(result.structuredContent, dict):
                    return failure(4, "Missing structured result")
                return {"version": 1, "ok": True, "exitCode": 0, "data": result.structuredContent}


def classify(error):
    if isinstance(error, BaseExceptionGroup):
        return classify(error.exceptions[0])
    if isinstance(error, httpx.HTTPStatusError) and error.response.status_code in (401, 403):
        return failure(3, "Access denied")
    if isinstance(error, McpError) and error.error.code == -32602:
        return failure(1, "Unknown tool or invalid arguments")
    return failure(4, "MCP request failed")


def main():
    try:
        url = os.environ["MIREL_MCP_URL"]
        token = os.environ["MIREL_MCP_TOKEN"]
        parsed = urlsplit(url)
        local = parsed.hostname in ("127.0.0.1", "::1", "localhost")
        if (not parsed.hostname or parsed.username is not None or parsed.query or parsed.fragment
                or not (parsed.scheme == "https" or local and parsed.scheme == "http") or not token.strip()):
            raise ValueError
        from_history = len(sys.argv) == 4 and sys.argv[1:3] == ["revision_status","--receipt"]
        profiled = len(sys.argv) == 4 and sys.argv[2] == "--profile"
        raw = None
        if from_history:
            args = workspace.revision_request(Path.cwd(), sys.argv[3])
        elif len(sys.argv) == 3 and sys.argv[1] == "upload":
            raw = read_workbook(sys.argv[2])
        elif (not profiled and len(sys.argv) != 2) or sys.argv[1] not in ("search", "describe", "validate", "preview", "generate"):
            raise ValueError
        if sys.argv[1] == "generate":
            directory = Path(os.environ["PROMARKER_OUTPUT"])
            if not directory.is_absolute() or not directory.is_dir():
                raise ValueError
        if not from_history:
            args = json.load(sys.stdin, object_pairs_hook=unique_keys)
        json.dumps(args, allow_nan=False)
        if not isinstance(args, dict):
            raise ValueError
        if profiled:
            try:
                args, pinned = profile_request(Path.cwd(), sys.argv[3], sys.argv[1], args)
            except (ValueError, RecursionError, OSError):
                return failure(2, "Invalid project profile or input overrides")
    except (KeyError, ValueError, RecursionError, OSError):
        return failure(2, "Expected MIREL_MCP_URL, MIREL_MCP_TOKEN, search|describe|validate|preview|generate [--profile NAME] or upload relative.xlsx and JSON object, or revision_status --receipt PATH (generate requires PROMARKER_OUTPUT)")
    try:
        result = asyncio.run(asyncio.wait_for(invoke(url, token, sys.argv[1], args, raw), timeout=30))
        if from_history and result["ok"]:
            data = result["data"]
            active = data.get("activeSerials")
            if (not args.items() <= data.items() or not isinstance(active, list)
                    or not all(isinstance(v, str) and v for v in active)
                    or data.get("state") != ("retired" if not active else
                                             "current" if args["serial"] in active else "superseded")):
                return failure(4, "Inconsistent revision status")
        if profiled and result["ok"]:
            data = result["data"]
            if (data.get("id") != args["id"] or data.get("serial") != args["serial"]
                    or (sys.argv[1] in ("preview", "generate") and data.get("stencilSha256") != pinned)):
                return failure(4, "Project revision mismatch")
        if result["ok"] and sys.argv[1] == "generate":
            return save_archive(result["data"], args, directory)
        return result
    except Exception as error:
        return classify(error)


if __name__ == "__main__":
    result = main()
    print(json.dumps(result, ensure_ascii=False))
    sys.exit(result["exitCode"])
