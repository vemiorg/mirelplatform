"""Loopback-only interoperability probe. Launched by McpHttpTest."""
import asyncio
import json
import os
from pathlib import Path
import subprocess
import sys
import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client


def cli(url, operation, args, expected=0):
    env = dict(os.environ, MIREL_MCP_URL=url, MIREL_MCP_TOKEN=os.environ["MIREL_MCP_TEST_TOKEN"])
    result = subprocess.run([sys.executable, "-I", str(Path(__file__).with_name("mirel.py")), operation],
                            input=json.dumps(args), text=True, env=env, timeout=12, capture_output=True)
    assert result.returncode == expected, result.stderr
    output = json.loads(result.stdout)
    assert output["exitCode"] == expected
    return output


async def main(url):
    if not url.startswith("http://127.0.0.1:"):
        raise ValueError("expected a local test server")
    headers = {"Authorization": "Bearer " + os.environ["MIREL_MCP_TEST_TOKEN"]}
    async with httpx.AsyncClient(headers=headers, trust_env=False) as client:
        async with streamable_http_client(url, http_client=client, terminate_on_close=False) as (rx, tx, _):
            async with ClientSession(rx, tx) as session:
                init = await session.initialize()
                assert init.protocolVersion == "2025-11-25"
                tools = await session.list_tools()
                assert {t.name for t in tools.tools} == {"promarker_search", "promarker_describe"}
                found = await session.call_tool("promarker_search", {"query": "boundary"})
                row, = found.structuredContent["stencils"]
                assert row["id"] == "/samples/python-boundary"
                args = {"id": row["id"], "serial": row["serial"]}
                result = await session.call_tool("promarker_describe", args)
                assert result.structuredContent["inputs"][0]["id"] == "forbidden"
                missing = await session.call_tool("promarker_describe", dict(args, serial="991231Z"))
                assert missing.isError
                assert cli(url, "search", {"query": "boundary"})["data"] == found.structuredContent
                assert cli(url, "describe", args)["data"] == result.structuredContent
                assert not cli(url, "describe", dict(args, serial="991231Z"), 1)["ok"]
                print("MCP SDK and CLI read probe passed")


if __name__ == "__main__":
    asyncio.run(main(sys.argv[1]))
