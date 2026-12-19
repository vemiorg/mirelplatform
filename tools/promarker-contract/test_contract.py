"""No network or real workbook. Exercise SDK calls and a binary HTTP mock."""

from copy import deepcopy
from functools import wraps
from io import BytesIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import httpx
from mcp.shared.memory import create_connected_server_and_client_session
from openpyxl import Workbook

from contract import ContractLab, Invalid, MAPPING, ROOT, digest


def workbook(nullable=True):
    book = Workbook()
    sheet = book.active
    sheet.title = "Definitions"
    sheet.append(["table", "name", "type", "nullable", "length", "index"])
    sheet.append(["order", "id", "integer", False, None, "by_id"])
    sheet.append(["product", "code", "string", False, 12, "by_code"])
    sheet.append([])
    sheet.append(["product", "price", "integer", nullable])
    buf = BytesIO()
    book.save(buf)
    return buf.getvalue()


def connected(test):
    @wraps(test)
    async def run(self):
        async with create_connected_server_and_client_session(
            self.lab.server()
        ) as client:
            self.client = client
            await test(self)

    return run


class Tests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.lab = ContractLab()

    async def example(self, folder):
        req = json.loads((ROOT / folder / "input.json").read_text())
        result = await self.client.call_tool(
            "promarker_describe", {"id": req["id"], "serial": req["serial"]}
        )
        self.assertFalse(result.isError)
        spec = result.structuredContent
        self.assertEqual(
            spec["inputSchema"], json.loads((ROOT / folder / "schema.json").read_text())
        )
        req["pin"] = spec["pin"]
        return req

    async def check(self, req, code=None, pointer="", cell=None):
        result = await self.client.call_tool("promarker_validate", req)
        if code is None:
            self.assertFalse(result.isError, result.content)
            self.assertEqual(result.structuredContent, {"valid": True})
        else:
            self.assertTrue(result.isError)
            diag = {"code": code, "pointer": pointer}
            if cell:
                diag["cell"] = cell
            self.assertEqual(
                result.structuredContent,
                {"error": "invalid_inputs", "diagnostics": [diag]},
            )

    @connected
    async def test_inline(self):
        for folder in ("table", "menu"):
            req = await self.example(folder)
            await self.check(req)
            self.assertEqual(self.lab.resolve(req), req["inputs"])
        self.assertFalse(self.lab.uploads)

    @connected
    async def test_nested_diagnostics(self):
        req = await self.example("table")
        for keys, value, code, pointer in [
            (
                ("table", "columns", 1, "nullable"),
                "false",
                "type",
                "/table/columns/1/nullable",
            ),
            (("indexes", 0, "keys", 0), "missing", "reference", "/indexes/0/keys/0"),
            (
                ("table", "columns", 1, "name"),
                "code",
                "duplicate",
                "/table/columns/1/name",
            ),
            (("options", "unknown"), "private", "additionalProperties", "/options"),
            (("options", "audit"), None, "type", "/options/audit"),
            (("table",), "{}", "type", "/table"),
        ]:
            bad = deepcopy(req)
            cursor = bad["inputs"]
            for k in keys[:-1]:
                cursor = cursor[k]
            cursor[keys[-1]] = value
            await self.check(bad, code, pointer)
        await self.check(dict(req, pin="old"), "stale_revision")
        menu = await self.example("menu")
        del menu["inputs"]["sections"][0]["actions"][0]["visible"]
        await self.check(menu, "required", "/sections/0/actions/0/visible")

    async def from_file(self, raw):
        def receive(request):
            self.assertEqual(request.method, "POST")
            self.assertEqual(request.content, raw)
            self.assertNotIn("filename", request.headers)
            return httpx.Response(
                201,
                json=self.lab.upload(
                    request.content, request.headers["X-Content-SHA256"]
                ),
            )

        with (
            TemporaryDirectory() as tmp,
            httpx.Client(transport=httpx.MockTransport(receive)) as client,
        ):
            path = Path(tmp) / "definitions.xlsx"
            path.write_bytes(raw)
            # Send the selected file unchanged. Neither path nor bytes are passed to the MCP tool.
            body = path.read_bytes()
            receipt = client.post(
                "https://example.invalid/uploads",
                content=body,
                headers={
                    "Content-Type": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "X-Content-SHA256": digest(body),
                },
            ).json()
        req = await self.example("table")
        del req["inputs"]["table"], req["inputs"]["indexes"]
        req["bindings"] = [
            dict(receipt, mapping=MAPPING, selector={"tableId": "product"})
        ]
        self.assertNotIn("definitions.xlsx", json.dumps(req))
        return req

    @connected
    async def test_unchanged_upload_matches_direct_input(self):
        req = await self.from_file(workbook())
        await self.check(req)
        expected = await self.example("table")
        self.assertEqual(self.lab.resolve(req), expected["inputs"])
        self.assertEqual(self.lab.resolve(req)["options"]["tags"], ["01", "02"])

    @connected
    async def test_original_position(self):
        await self.check(
            await self.from_file(workbook("false")),
            "type",
            "/table/columns/1/nullable",
            "Definitions!D5",
        )

    @connected
    async def test_source_constraints(self):
        req = await self.from_file(workbook())
        for change, code in [
            ({"sha256": "changed"}, "unavailable"),
            ({"uploadId": "missing"}, "unavailable"),
            ({"mapping": "unlisted"}, "mapping"),
            ({"selector": {"tableId": "missing"}}, "unavailable"),
            ({"selector": {"where": "any"}}, "selector"),
            ({"fileId": "generic"}, "source"),
        ]:
            bad = deepcopy(req)
            bad["bindings"][0].update(change)
            await self.check(bad, code)
        await self.check(dict(req, bindings=req["bindings"] * 2), "source_conflict")
        await self.check(
            dict(req, inputs=dict(req["inputs"], indexes=[])), "source_conflict"
        )
        menu = await self.example("menu")
        await self.check(dict(menu, bindings=req["bindings"]), "mapping")
        self.lab.uploads.clear()
        await self.check(req, "unavailable")

    def test_invalid_upload_digest(self):
        with self.assertRaisesRegex(Invalid, "digest"):
            self.lab.upload(workbook(), "changed")
        self.assertFalse(self.lab.uploads)
