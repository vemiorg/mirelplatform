"""Run the production CLI against StructuredHttpTest's loopback server."""
import json
import os
from pathlib import Path
import subprocess
import sys
import zipfile


def cli(command, args, *extra, expected=0):
    result = subprocess.run(
        [sys.executable, "-I", str(Path(__file__).with_name("mirel.py")), command, *extra],
        input=json.dumps(args), capture_output=True, text=True, timeout=15,
    )
    data = json.loads(result.stdout)
    assert result.returncode == expected == data["exitCode"], data.get("error")
    return data if expected else data["data"]


if __name__ == "__main__":
    assert os.environ["MIREL_MCP_URL"].startswith("http://127.0.0.1:")
    example = Path(__file__).parents[1] / "promarker-contract" / "table" / "input.json"
    args = json.loads(example.read_text())
    values = args.pop("inputs")
    desc = cli("describe", args)
    args["pin"] = desc["pin"]
    assert desc["generationAllowed"]
    wrong = dict(values, options=dict(values["options"], audit="false"))
    issue = cli("validate", dict(args, inputs=wrong), expected=1)
    assert issue["diagnostics"] == [{"code": "type", "pointer": "/options/audit"}]
    inline = cli("preview", dict(args, inputs=values))
    mapping = "table-and-indexes-v1"
    receipt = cli("upload", dict(args, mapping=mapping), "definitions.xlsx")
    args["bindings"] = [dict(mapping=mapping, selector={"tableId": "product"},
                             uploadId=receipt["uploadId"], sha256=receipt["sha256"])]
    args["inputs"] = {k: values[k] for k in ("module", "options")}
    assert cli("validate", args)["valid"]
    preview = cli("preview", args)
    assert preview["files"] == inline["files"]
    out = cli("generate", dict(args, previewToken=preview["previewToken"], previewFiles=preview["files"]))
    assert out["files"] == preview["files"]
    with zipfile.ZipFile(out["archive"]) as archive:
        assert archive.read("generated/definition.txt").decode() == (
            "sales.product\ncode string(12) nullable=false\nprice integer nullable=true\n"
            "by_code: code\naudit=false\ntags=01,02\nnote=-\n"
        )
