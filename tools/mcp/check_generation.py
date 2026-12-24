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
sys.dont_write_bytecode = True
sys.path.insert(0, str(HERE))
from mirel import save_archive


def run(script, *args, body=None, expected=0):
    result = subprocess.run([sys.executable, "-I", str(script), *args], input=json.dumps(body),
                            capture_output=True, text=True, timeout=15, cwd=HERE.parents[1])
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
                    "promarker_" + n for n in ["search", "describe", "validate", "preview", "generate"]}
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
                profile = ("--profile", "boundary-check")
                bad_input = {"inputs": {"forbidden": "not.valid"}}
                cli = HERE / "mirel.py"
                detail = run(cli, "describe", *profile, body={})["data"]
                assert detail["generationAllowed"] and detail["inputs"][0]["hasDefault"]
                assert detail["inputs"][0]["validation"]["maxLength"] == 64
                for command in ("validate", "generate"):
                    invalid = run(cli, command, *profile, body=bad_input, expected=1)
                    assert invalid["error"] == "invalid_inputs"
                    assert invalid["errors"] == [{"field": "forbidden", "code": "PATTERN_MISMATCH"}]
                    assert "not.valid" not in json.dumps(invalid)
                assert run(cli, "validate", *profile, body={})["data"]["valid"]
                before = set(root.glob("*.zip"))
                preview = run(cli, "preview", *profile, body={})["data"]
                assert set(preview) == {"id", "serial", "stencilSha256", "files"}
                assert len(preview["files"]) == 4 and before == set(root.glob("*.zip"))
                sample = run(cli, "generate", *profile, body={})["data"]
                assert sorted(preview["files"], key=lambda f: f["path"]) == sample["files"]
                bad = dict(request, inputs={"serialNo": "fake"})
                assert (await session.call_tool("promarker_generate", bad)).isError
                assert run(HERE / "mirel.py", "validate", body=bad, expected=1)["error"] == "invalid_inputs"
                # Reuse the established SDK session for a second generation, with the same ZIP checks as the CLI.
                second = {"id":sample["id"], "serial":sample["serial"], "inputs":{"forbidden":"sqlite3"}}
                alternate = await session.call_tool("promarker_generate", second)
                assert not alternate.isError
                revised = save_archive(alternate.structuredContent, second, root)["data"]
                assert revised["stencilSha256"] == sample["stencilSha256"]
    # Exercise mirelplatform's own profile and the actual generated dependency checker.
    boundary = root / "boundary"
    boundary.mkdir()
    source = HERE.parents[1] / "backend/src/main/resources/promarker/stencil/samples/samples/python-boundary/261218A"
    supplied = root / "boundary.json"
    profile_inputs = json.loads((HERE.parents[1] / ".promarker/project.json").read_text())["profiles"]["boundary-check"]["inputs"]
    assert profile_inputs == {"forbidden": "httpx"}
    supplied.write_text(json.dumps(profile_inputs))
    pinned = [sample["archive"], "--id", sample["id"], "--serial", sample["serial"], "--inputs", str(supplied),
              "--digest", sample["stencilSha256"], "--source", str(source), "--root", str(boundary)]
    review = run(WORKSPACE, "plan", *pinned)
    assert len(review["files"]) == 4 and all(f["action"] == "create" for f in review["files"])
    installed = run(WORKSPACE, "apply", *pinned, "--approve", review["plan_sha256"])
    assert run(WORKSPACE, "verify", *pinned)["verified"]
    checker = (source / "files/tools/check_boundary.py.ftl").read_text().replace("${forbidden}", "httpx")
    assert (boundary / "tools/check_boundary.py").read_text() == checker
    # Check the repository's actual profile code. Inject a regression only into a temporary copy.
    script = boundary / "tools/check_boundary.py"
    clean = subprocess.run([sys.executable, "-I", str(script)], cwd=HERE, capture_output=True, timeout=10)
    assert clean.returncode == 0, clean.stderr
    domain = boundary / "domain"
    domain.mkdir()
    profile_code = (HERE / "domain/profile.py").read_text()
    candidate = domain / "profile.py"
    for text, expected in [("import httpx\n" + profile_code, 1), (profile_code, 0)]:
        candidate.write_text(text)
        checked = subprocess.run([sys.executable, "-I", str(script)], cwd=boundary, capture_output=True, timeout=10)
        assert checked.returncode == expected
    # Test the two real server archives only in the disposable project.
    revised_inputs = root / "new-inputs.json"
    revised_inputs.write_text(json.dumps({"forbidden":"sqlite3"}))
    upgrade = [revised["archive"], "--previous", sample["archive"], "--receipt", installed["receipt"],
               "--id", sample["id"], "--serial", sample["serial"], "--inputs", str(revised_inputs),
               "--digest", revised["stencilSha256"], "--source", str(source), "--root", str(boundary)]
    script.write_text(checker + "\n# local change")
    blocked = run(WORKSPACE, "upgrade", *upgrade, expected=1)
    assert any(f["action"] == "conflict" for f in blocked["files"])
    script.write_text(checker)
    change = run(WORKSPACE, "upgrade", *upgrade)
    updated = run(WORKSPACE, "upgrade", *upgrade, "--approve", change["plan_sha256"])
    assert script.read_text() == checker.replace("httpx", "sqlite3")
    undo = [revised["archive"], "--previous", sample["archive"], "--receipt", updated["receipt"],
            "--root", str(boundary)]
    reverse = run(WORKSPACE, "undo", *undo)
    run(WORKSPACE, "undo", *undo, "--approve", reverse["plan_sha256"])
    assert run(WORKSPACE, "verify", *pinned)["verified"]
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
