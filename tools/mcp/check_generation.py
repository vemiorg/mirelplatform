"""McpBrowserTest only. Use the real SDK and a disposable destination, never a user checkout."""
import asyncio
import json
import os
from pathlib import Path
import ssl
import subprocess
import sys
import tempfile
from urllib.parse import urlsplit

import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client

HERE = Path(__file__).resolve().parent
WORKSPACE = HERE.parent / "promarker-workspace" / "workspace.py"


def run(script, *args, body=None, expected=0):
    result = subprocess.run([sys.executable, "-I", str(script), *args], input=json.dumps(body),
                            capture_output=True, text=True, timeout=15)
    assert result.returncode == expected, (script.name, args[0], result.returncode)
    return json.loads(result.stdout)


async def check(root):
    url = os.environ["MIREL_MCP_URL"]
    assert urlsplit(url).hostname == "127.0.0.1" and url.startswith("https://")
    os.environ["PROMARKER_OUTPUT"] = str(root)
    headers = {"Authorization": "Bearer " + os.environ["MIREL_MCP_TOKEN"]}
    request = {"id": "/live/boundary", "serial": "261218A", "inputs": {"field": "World"}}
    async with httpx.AsyncClient(headers=headers, verify=ssl.create_default_context(), trust_env=False) as client:
        async with streamable_http_client(url, http_client=client, terminate_on_close=False) as (rx, tx, _):
            async with ClientSession(rx, tx) as session:
                await session.initialize()
                assert {t.name for t in (await session.list_tools()).tools} == {
                    "promarker_" + n for n in ["search", "describe", "validate", "generate"]}
                for command, args in [("search", {"query": "boundary"}),
                                      ("describe", {"id": request["id"], "serial": request["serial"]}),
                                      ("validate", request), ("generate", request)]:
                    reply = await session.call_tool("promarker_" + command, args)
                    assert not reply.isError
                    cli = run(HERE / "mirel.py", command, body=args)["data"]
                    if command == "generate":
                        generated = cli
                        assert cli["archiveSha256"] == reply.structuredContent["archiveSha256"]
                    else:
                        assert cli == reply.structuredContent
                        assert not list(root.glob("*.zip"))
                bad = dict(request, inputs={"serialNo": "fake"})
                assert (await session.call_tool("promarker_generate", bad)).isError
                assert run(HERE / "mirel.py", "validate", body=bad, expected=1)["error"] == "invalid_inputs"
    target = root / "target"
    target.mkdir()
    inputs = root / "inputs.json"
    inputs.write_text(json.dumps(request["inputs"]))
    args = [generated["archive"], "--id", request["id"], "--serial", request["serial"], "--inputs", str(inputs),
            "--digest", generated["stencilSha256"], "--source", os.environ["MCP_TEST_SOURCE"], "--root", str(target)]
    plan = run(WORKSPACE, "plan", *args)
    assert "Hello World!" in plan["files"][0]["diff"]
    run(WORKSPACE, "apply", *args, "--approve", "invalid", expected=1)
    assert not list(target.iterdir())
    run(WORKSPACE, "apply", *args, "--approve", plan["plan_sha256"])
    assert run(WORKSPACE, "verify", *args)["verified"]
    assert (target / "hello.txt").read_text() == "Hello World!"


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp:
        asyncio.run(check(Path(tmp)))
    print("MCP_GENERATION_OK")
