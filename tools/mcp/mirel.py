"""Read-only CLI for the shared MCP endpoint. JSON request on stdin, JSON result on stdout."""
import asyncio
import json
import os
import sys
from urllib.parse import urlsplit

import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client
from mcp.shared.exceptions import McpError


def failure(code, message):
    return {"version": 1, "ok": False, "exitCode": code, "error": message}


async def invoke(url, token, command, args):
    headers = {"Authorization": "Bearer " + token}
    async with httpx.AsyncClient(headers=headers, trust_env=False, follow_redirects=False) as client:
        async with streamable_http_client(url, http_client=client, terminate_on_close=False) as (rx, tx, _):
            async with ClientSession(rx, tx) as session:
                await session.initialize()
                result = await session.call_tool("promarker_" + command, args)
                if result.isError:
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
        if len(sys.argv) != 2 or sys.argv[1] not in ("search", "describe"):
            raise ValueError
        args = json.load(sys.stdin)
        if not isinstance(args, dict):
            raise ValueError
    except (KeyError, ValueError, RecursionError):
        return failure(2, "Expected MIREL_MCP_URL, MIREL_MCP_TOKEN, search|describe and JSON object")
    try:
        return asyncio.run(asyncio.wait_for(invoke(url, token, sys.argv[1], args), timeout=30))
    except Exception as error:
        return classify(error)


if __name__ == "__main__":
    result = main()
    print(json.dumps(result, ensure_ascii=False))
    sys.exit(result["exitCode"])
