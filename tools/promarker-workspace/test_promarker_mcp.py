import os
from pathlib import Path
import sys
import tempfile
import unittest

from test_promarker import BOUNDARY, cli

SERVER = Path(__file__).resolve().with_name("promarker_mcp.py")


@unittest.skipUnless(os.getenv("PROMARKER_MCP_TEST") == "1", "requires MCP SDK")
class McpTest(unittest.IsolatedAsyncioTestCase):
    async def test_stdio_contract(self):
        from mcp import ClientSession, StdioServerParameters
        from mcp.client.stdio import stdio_client

        with tempfile.TemporaryDirectory() as temp:
            env = {key: os.environ[key] for key in ("PROMARKER_URL", "PROMARKER_TOKEN") if key in os.environ}
            env["PROMARKER_OUTPUT"] = temp
            params = StdioServerParameters(command=sys.executable, args=["-I", str(SERVER)], env=env)
            async with stdio_client(params) as streams, ClientSession(*streams) as session:
                await session.initialize()
                tools = await session.list_tools()
                self.assertEqual({t.name for t in tools.tools}, {"search", "describe", "validate", "generate"})
                bad = await session.call_tool("describe", {**BOUNDARY, "serial": "*"})
                self.assertTrue(bad.isError)
                self.assertEqual(bad.structuredContent["exitCode"], 2)
                if os.getenv("PROMARKER_LIVE") != "1":
                    return
                for cmd, payload in [("search", {"query": "boundary"}), ("describe", BOUNDARY),
                                     ("validate", BOUNDARY),
                                     ("validate", {**BOUNDARY, "inputs": {"forbidden": "a-b"}})]:
                    result = await session.call_tool(cmd, payload)
                    self.assertEqual(result.structuredContent, cli(cmd, payload, env))
                    self.assertEqual(result.isError, not result.structuredContent["ok"])
                result = await session.call_tool("generate", BOUNDARY)
                self.assertFalse(result.isError, result.content)
                generated = result.structuredContent["data"]
                self.assertEqual(generated["files"], cli("generate", BOUNDARY, env)["data"]["files"])
                self.assertTrue(Path(generated["archive"]).is_file())
