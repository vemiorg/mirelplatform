"""Executable design for trusted synthetic inputs. No production endpoints or storage."""

from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
from uuid import uuid4

from jsonschema import Draft202012Validator
from mcp.server import Server
from mcp.types import CallToolResult, TextContent, Tool
from openpyxl import load_workbook

ROOT = Path(__file__).parent
MAPPING = "table-and-indexes-v1"


class Invalid(Exception):
    def __init__(self, code, pointer="", cell=None):
        self.detail = {"code": code, "pointer": pointer}
        if cell:
            self.detail["cell"] = cell
        super().__init__(code)


def require(condition, code):
    if not condition:
        raise Invalid(code)


def digest(data):
    return sha256(data).hexdigest()


def nodes(value, parts, path=""):
    """Walk a trusted rule's fixed keys and array wildcards."""
    if not parts:
        yield path, value
    elif parts[0] == "*":
        for i, item in enumerate(value):
            yield from nodes(item, parts[1:], f"{path}/{i}")
    else:
        key = parts[0]
        yield from nodes(value[key], parts[1:], f"{path}/{key}")


def validate(model, schema, rules, locations):
    def fail(code, path):
        raise Invalid(code, path, locations.get(path))

    for error in Draft202012Validator(schema).iter_errors(model):
        path = list(error.absolute_path)
        if error.validator == "required":
            path.append(
                next(k for k in error.validator_value if k not in error.instance)
            )
        pointer = "".join(
            "/" + str(k).replace("~", "~0").replace("/", "~1") for k in path
        )
        fail(error.validator, pointer)

    for rule in rules:
        if "unique" in rule:
            seen = set()
            for path, value in nodes(model, rule["unique"].split("/")[1:]):
                if value in seen:
                    fail("duplicate", path)
                seen.add(value)
        else:
            keys = {v for _, v in nodes(model, rule["target"].split("/")[1:])}
            for path, value in nodes(model, rule["source"].split("/")[1:]):
                if value not in keys:
                    fail("reference", path)


def import_table(raw, table_id):
    """Fixture layout only. Retain physical coordinates independently of selected row order."""
    book = load_workbook(BytesIO(raw), read_only=True, data_only=False)
    try:
        require("Definitions" in book.sheetnames, "mapping")
        sheet = book["Definitions"]
        rows = sheet.iter_rows()
        header = ("table", "name", "type", "nullable", "length", "index")
        require(tuple(c.value for c in next(rows, ())) == header, "mapping")
        columns, indexes, locations = [], [], {}
        for row in rows:
            if all(c.value is None for c in row):
                continue
            require(all(c.data_type not in ("e", "f") for c in row), "cell_type")
            if row[0].value != table_id:
                continue
            column = {}
            for field, cell in zip(header[1:5], row[1:5]):
                if cell.value is not None:
                    locations[f"/table/columns/{len(columns)}/{field}"] = (
                        f"Definitions!{cell.coordinate}"
                    )
                    column[field] = cell.value
            columns.append(column)
            if row[5].value is not None:
                locations[f"/indexes/{len(indexes)}/name"] = (
                    f"Definitions!{row[5].coordinate}"
                )
                indexes.append({"name": row[5].value, "keys": [row[1].value]})
        require(columns, "unavailable")
        return {
            "table": {"name": table_id, "columns": columns},
            "indexes": indexes,
        }, locations
    finally:
        book.close()


class ContractLab:
    """One in-memory test session. Upload bytes stay outside MCP arguments."""

    def __init__(self):
        self.catalog = {}
        self.uploads = {}
        for folder in ("table", "menu"):
            root = ROOT / folder
            settings = (root / "stencil-settings.yml").read_bytes()
            stencil = json.loads(settings)["stencil"]
            contract = stencil["inputContract"]
            schema = (root / contract["schema"]).read_bytes()
            Draft202012Validator.check_schema(json.loads(schema))
            cfg = stencil["config"]
            key = cfg["id"], cfg["serial"]
            self.catalog[key] = dict(
                pin=digest(settings + b"\x00" + schema),
                schemaVersion=contract["schemaVersion"],
                inputSchema=json.loads(schema),
                rules=contract["rules"],
                mappings=contract.get("mappings", []),
            )

    def upload(self, raw, expected):
        require(digest(raw) == expected, "digest")
        upload_id = uuid4().hex
        self.uploads[upload_id] = raw
        return {"uploadId": upload_id, "sha256": expected}

    def resolve(self, request):
        spec = self.catalog.get((request["id"], request["serial"]))
        require(spec and request["pin"] == spec["pin"], "stale_revision")
        model = dict(request["inputs"])
        locations = {}
        if "bindings" in request:
            bindings = request["bindings"]
            require(len(bindings) == 1, "source_conflict")
            source = bindings[0]
            require(
                set(source) == {"mapping", "selector", "uploadId", "sha256"}, "source"
            )
            require(
                source["mapping"] in spec["mappings"] and source["mapping"] == MAPPING,
                "mapping",
            )
            selector = source["selector"]
            require(
                isinstance(selector, dict)
                and set(selector) == {"tableId"}
                and isinstance(selector["tableId"], str),
                "selector",
            )
            require(not model.keys() & {"table", "indexes"}, "source_conflict")
            require(isinstance(source["uploadId"], str), "source")
            raw = self.uploads.get(source["uploadId"])
            require(raw is not None and digest(raw) == source["sha256"], "unavailable")
            values, locations = import_table(raw, selector["tableId"])
            model.update(values)
        validate(model, spec["inputSchema"], spec["rules"], locations)
        return model

    def server(self):
        server = Server("structured-input-contract")
        string = {"type": "string", "minLength": 1}
        identity = {"id": string, "serial": string}

        @server.list_tools()
        async def tools():
            props = dict(
                identity,
                pin=string,
                inputs={"type": "object"},
                bindings={"type": "array", "items": {"type": "object"}},
            )
            return [
                Tool(
                    name="promarker_" + op,
                    description="Contract test only",
                    inputSchema={
                        "type": "object",
                        "additionalProperties": False,
                        "properties": fields,
                        "required": sorted(fields.keys() - {"bindings"}),
                    },
                )
                for op, fields in (("describe", identity), ("validate", props))
            ]

        @server.call_tool()
        async def call(name, arguments):
            try:
                if name == "promarker_describe":
                    result = self.catalog.get((arguments["id"], arguments["serial"]))
                    require(result, "unavailable")
                else:
                    require(name == "promarker_validate", "unavailable")
                    self.resolve(arguments)
                    result = {"valid": True}
                return CallToolResult(
                    content=[TextContent(type="text", text="ok")],
                    structuredContent=result,
                )
            except Invalid as error:
                return CallToolResult(
                    isError=True,
                    content=[TextContent(type="text", text="invalid_inputs")],
                    structuredContent={
                        "error": "invalid_inputs",
                        "diagnostics": [error.detail],
                    },
                )

        return server
