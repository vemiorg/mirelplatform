"""Server build check. Only synthetic requests are passed to the worker on stdin."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from openpyxl import Workbook

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE / "starter"))
import preview


def render(command, source, case, *binding, problem=None):
    raw, plan = preview.snapshot(source, case, *binding)
    reply = subprocess.run(command, input=raw, stdout=subprocess.PIPE, check=True, timeout=25)
    data = json.loads(reply.stdout, object_pairs_hook=preview.unique)
    if problem:
        issue = (data.get("diagnostics") or data["errors"])[0]
        if data["error"] != "invalid_inputs" or not problem.items() <= issue.items() or "outputs" in data:
            raise AssertionError(f"{case.name} expected {problem}, got {issue}")
        return
    if "error" in data:
        raise AssertionError(f"{case.name}: {data['error']} {data.get('diagnostics')}")
    return preview.verify(data, plan)


def check(command, root):
    simple = root / "simple"
    (simple / "files").mkdir(parents=True)
    (simple / "stencil-settings.yml").write_text(
        "stencil:\n  config: {id: /example/check, serial: 261219A}\n"
        "  dataElement: [{id: name}]\n"
        "  dataDomain: [{id: name, type: text, validation: {required: true}}]\n",
        encoding="utf-8")
    (simple / "files/name.ftl").write_text("${name}", encoding="utf-8")
    form = root / "form.json"
    form.write_bytes(preview.encode({"name": "mirel"}))
    if render(command, simple, form) != {"name": b"mirel"}:
        raise AssertionError("wrong scalar output")
    form.write_bytes(b"{}")
    render(command, simple, form, problem={"field": "name", "code": "REQUIRED"})
    print("scalar: generated text and missing field validated")

    for name in ("table", "menu"):
        sample = HERE.parent / "promarker-contract" / name
        source = root / name
        shutil.copytree(sample, source, ignore=shutil.ignore_patterns("input.json"))
        args = json.loads((sample / "input.json").read_text(encoding="utf-8"))
        case = root / (name + ".json")
        case.write_bytes(preview.encode(args["inputs"]))
        outputs = render(command, source, case)
        report = preview.compare(outputs, HERE / "expected" / name, None)
        if report["changes"]:
            raise AssertionError(f"{name}: {report['changes']}")
        if outputs != render(command, source, case):
            raise AssertionError(f"{name} produced different bytes on retry")
        print(f"{name}: matches golden, reproducible")
        if name != "table":
            continue
        values = args["inputs"]
        values["indexes"][0]["keys"] = ["missing"]
        case.write_bytes(preview.encode(values))
        render(command, source, case, problem={"code": "reference", "pointer": "/indexes/0/keys/0"})
        case.write_bytes(preview.encode({k: values[k] for k in ("module", "options")}))
        workbook = Workbook()
        sheet = workbook.active
        sheet.title = "Definitions"
        sheet.append(["table", "name", "type", "nullable", "length", "index"])
        sheet.append(["other", "ignored", "integer", True])
        sheet.append(["product", "code", "string", False, 12, "by_code"])
        sheet.append([])
        sheet.append(["product", "price", "integer", True])
        book = root / "synthetic.xlsx"
        workbook.save(book)
        binding = (book, "table-and-indexes-v1", {"tableId": "product"})
        if outputs != render(command, source, case, *binding):
            raise AssertionError("workbook differs from inline input")
        sheet["D5"] = "true"
        workbook.save(book)
        render(command, source, case, *binding,
               problem={"pointer": "/table/columns/1/nullable", "cell": "Definitions!D5"})
        sheet["D5"] = "=1+1"
        workbook.save(book)
        render(command, source, case, *binding, problem={"code": "cell_type"})
        print("table: Excel matches direct input, bad references, cell types and formulas rejected")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", nargs=argparse.REMAINDER, help="server worker command with arguments")
    args = parser.parse_args()
    if not args.command:
        parser.error("specify the server worker to test")
    with tempfile.TemporaryDirectory() as folder:
        check(args.command, Path(folder).resolve())
