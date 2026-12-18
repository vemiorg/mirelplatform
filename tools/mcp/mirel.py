"""ProMarker CLI for the shared MCP endpoint. JSON request on stdin, JSON result on stdout."""
import asyncio
import base64
from pathlib import Path
import ssl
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


async def invoke(url, token, command, args):
    headers = {"Authorization": "Bearer " + token}
    async with httpx.AsyncClient(headers=headers, verify=ssl.create_default_context(), trust_env=False, follow_redirects=False) as client:
        async with streamable_http_client(url, http_client=client, terminate_on_close=False) as (rx, tx, _):
            async with ClientSession(rx, tx) as session:
                await session.initialize()
                result = await session.call_tool("promarker_" + command, args)
                if result.isError:
                    reason = (result.structuredContent or {}).get("error")
                    if reason in ("invalid_inputs", "unsupported_inputs"):
                        error = failure(1, reason)
                        issues = result.structuredContent.get("errors")
                        if isinstance(issues, list):
                            error["errors"] = issues
                        return error
                    return failure(1, "Tool result unavailable")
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
        profiled = len(sys.argv) == 4 and sys.argv[2] == "--profile"
        if (not profiled and len(sys.argv) != 2) or sys.argv[1] not in ("search", "describe", "validate", "preview", "generate"):
            raise ValueError
        if sys.argv[1] == "generate":
            directory = Path(os.environ["PROMARKER_OUTPUT"])
            if not directory.is_absolute() or not directory.is_dir():
                raise ValueError
        args = json.load(sys.stdin)
        if not isinstance(args, dict):
            raise ValueError
        if profiled:
            try:
                args, pinned = profile_request(Path.cwd(), sys.argv[3], sys.argv[1], args)
            except (ValueError, RecursionError, OSError):
                return failure(2, "Invalid project profile or input overrides")
    except (KeyError, ValueError, RecursionError):
        return failure(2, "Expected MIREL_MCP_URL, MIREL_MCP_TOKEN, search|describe|validate|preview|generate [--profile NAME] and JSON object (generate requires PROMARKER_OUTPUT)")
    try:
        result = asyncio.run(asyncio.wait_for(invoke(url, token, sys.argv[1], args), timeout=30))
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
