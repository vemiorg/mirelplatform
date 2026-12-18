"""Loopback-only interoperability probe. Launched by McpHttpTest."""
import asyncio
import os
import sys
import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client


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
                print("MCP SDK read probe passed")


if __name__ == "__main__":
    asyncio.run(main(sys.argv[1]))
