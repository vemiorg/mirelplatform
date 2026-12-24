import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client
from mcp.server.fastmcp.exceptions import ToolError

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import author_mcp
from author_mcp import preview


class AuthorTools(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        root = Path(folder.name).resolve()
        self.draft = root / "draft"
        (self.draft / "files").mkdir(parents=True)
        (self.draft / "stencil-settings.yml").write_text("settings")
        (self.draft / "files/a.ftl").write_text("synthetic")
        self.case = root / "test.json"
        self.case.write_text('{"name":"private-input"}')
        expected = root / "expected"
        expected.mkdir()
        self.golden = expected / "a"
        self.golden.write_text("example")
        self.url = "https://author.example.invalid" + preview.API
        self.raw, self.plan = preview.snapshot(self.draft, self.case)
        self.plan["endpoint"] = self.url
        confirm = preview.digest(preview.encode(self.plan))
        self.args = [str(self.draft),str(self.case),"--expected",str(expected),"--confirm",confirm]
        self.submit = ["--allow-submit","--tenant","team","--source-ref","org/app@" + "a"*40,"--serial","261219A"]
        self.output = preview.output_digest({"a":b"example"})
        self.keys = dict(request_sha256=self.plan["requestSha256"],output_sha256=self.output)
        self.reply = dict(self.plan, mode="draft", id="/test", serial="261219A", outputs={"a":"example"},
                          files=[dict(path="a",sha256=preview.digest(b"example"))])

    def server(self, extra):
        with patch.dict(os.environ, PROMARKER_AUTHOR_URL=self.url), patch.object(sys,"argv",["author",*self.args,*extra]):
            return author_mcp.create(author_mcp.arguments())

    async def test_stdio_plan_never_discloses_input_or_token(self):
        params = StdioServerParameters(command=sys.executable, args=["-IB",str(HERE / "author_mcp.py"),*self.args],
            env={"PROMARKER_AUTHOR_URL":self.url,"PROMARKER_AUTHOR_TOKEN":"private-token"})
        async with stdio_client(params) as (reader, writer), ClientSession(reader,writer) as session:
            await session.initialize()
            tools = await session.list_tools()
            self.assertEqual({t.name for t in tools.tools},
                {"promarker_draft_plan","promarker_draft_preview","promarker_draft_validate"})
            report = await session.call_tool("promarker_draft_plan",{})
            self.assertFalse(report.isError)
            self.assertIn(self.keys["request_sha256"],str(report))
            self.assertNotIn("private-",str(report))
            self.assertTrue((await session.call_tool("promarker_draft_submit",self.keys)).isError)

    async def test_submit_rechecks_golden_and_pinned_bytes(self):
        server = self.server(self.submit)
        self.assertEqual({t.name for t in await server.list_tools()},
            {"promarker_draft_plan","promarker_draft_preview","promarker_draft_validate","promarker_draft_submit"})
        self.case.write_text("{}")
        with self.assertRaises(ValueError):
            self.server(self.submit)
        with patch.object(preview,"post", return_value=self.reply) as post, patch.object(preview,"submit") as submit:
            submit.return_value = {"mode":"submitted"}
            await server.call_tool("promarker_draft_validate",{})
            await server.call_tool("promarker_draft_preview",{})
            post.assert_called_with(self.url,self.raw)
            with self.assertRaises(ToolError):
                await server.call_tool("promarker_draft_submit",dict(self.keys,output_sha256="0"*64))
            self.golden.write_text("changed")
            with self.assertRaises(ToolError):
                await server.call_tool("promarker_draft_submit",self.keys)
            submit.assert_not_called()
            self.golden.write_text("example")
            await server.call_tool("promarker_draft_submit",self.keys)
            self.assertEqual(submit.call_count,1)
            self.assertEqual(submit.call_args.args[1],self.raw)
            self.assertEqual(submit.call_args.args[2]["tenant"],"team")
