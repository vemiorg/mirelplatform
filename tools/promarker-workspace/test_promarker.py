import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

CLI = Path(__file__).resolve().with_name("promarker.py")
BOUNDARY = {"id": "/samples/python-boundary", "serial": "261218A"}


def cli(command, args, env):
    p = subprocess.run([sys.executable, "-I", str(CLI), command], env=env,
                       input=json.dumps(args), text=True, capture_output=True, timeout=45)
    result = json.loads(p.stdout)
    assert result["exitCode"] == p.returncode, result
    assert result["ok"] == (p.returncode == 0), result
    assert result["version"] == 1
    return result


class ContractTest(unittest.TestCase):
    def test_bad_request_rejected_before_http(self):
        for command, args in [("search", []), ("describe", {"id": "a", "serial": "*"}),
                              ("generate", {**BOUNDARY, "inputs": {"serialNo": "bad"}}),
                              ("validate", {**BOUNDARY, "inputs": []}),
                              ("generate", {**BOUNDARY, "path": "/tmp/example"}),
                              ("unknown", {})]:
            with self.subTest(command=command, args=args):
                self.assertEqual(cli(command, args, {})["exitCode"], 2)

    def test_requires_config_and_rejects_remote_cleartext(self):
        self.assertEqual(cli("search", {}, {})["exitCode"], 2)
        env = dict(PROMARKER_URL="http://example.invalid", PROMARKER_TOKEN="secret")
        self.assertEqual(cli("search", {}, env)["exitCode"], 2)


@unittest.skipUnless(os.getenv("PROMARKER_LIVE") == "1", "requires local ProMarker test profile")
class LiveTest(unittest.TestCase):
    def test_search_and_describe(self):
        found = cli("search", {"query": "BOUNDARY"}, os.environ)["data"]["stencils"]
        self.assertIn(BOUNDARY["id"], [s["id"] for s in found])
        result = cli("describe", BOUNDARY, os.environ)["data"]
        self.assertEqual(result["inputs"][0]["id"], "forbidden")
        self.assertTrue(result["inputs"][0]["validation"]["required"])
        self.assertEqual(result["serial"], BOUNDARY["serial"])

    def test_invalid_input_and_missing_revision_leave_no_output(self):
        with tempfile.TemporaryDirectory() as temp:
            env = dict(os.environ, PROMARKER_OUTPUT=temp)
            for command in ("validate", "generate"):
                result = cli(command, {**BOUNDARY, "inputs": {"forbidden": "a-b"}}, env)
                self.assertEqual(result["exitCode"], 1)
            self.assertEqual(cli("describe", {**BOUNDARY, "serial": "991231Z"}, env)["exitCode"], 1)
            self.assertFalse(list(Path(temp).iterdir()))

    def test_validate_then_generate_and_download(self):
        with tempfile.TemporaryDirectory() as temp:
            env = dict(os.environ, PROMARKER_OUTPUT=temp)
            args = {**BOUNDARY, "inputs": {"forbidden": "requests"}}
            self.assertTrue(cli("validate", args, env)["data"]["valid"])
            self.assertFalse(list(Path(temp).iterdir()))
            result = cli("generate", args, env)["data"]
            path = Path(result["archive"])
            self.assertEqual(path.resolve().parent, Path(temp).resolve())
            self.assertEqual(len(result["stencilSha256"]), 64)
            with zipfile.ZipFile(path) as archive:
                self.assertEqual(len(archive.namelist()), 4)
                for name in archive.namelist():
                    self.assertIn(b"requests", archive.read(name))
            self.assertNotEqual(cli("generate", args, env)["data"]["archive"], str(path))

    def test_hello_world_compatibility(self):
        args = {"id": "/samples/hello-world", "serial": "250913A",
                "inputs": {"userName": "Alice", "language": "ja"}}
        with tempfile.TemporaryDirectory() as temp:
            result = cli("generate", args, dict(os.environ, PROMARKER_OUTPUT=temp))
            with zipfile.ZipFile(result["data"]["archive"]) as archive:
                self.assertIn(b"Alice", archive.read(archive.namelist()[0]))

    def test_generated_zip_handoff_to_review_and_apply(self):
        args = {**BOUNDARY, "inputs": {"forbidden": "sqlite3"}}
        with tempfile.TemporaryDirectory() as temp:
            base = Path(temp).resolve()
            env = dict(os.environ, PROMARKER_OUTPUT=temp)
            result = cli("generate", args, env)["data"]
            target = base / "checkout"
            target.mkdir()
            inputs = base / "inputs.json"
            inputs.write_text(json.dumps(args["inputs"]))
            source = (CLI.parents[2] / "backend/src/main/resources/promarker"
                      / "stencil/samples/samples/python-boundary/261218A")
            tool = [sys.executable, "-I", str(CLI.with_name("workspace.py"))]
            options = [result["archive"], "--root", str(target), "--inputs", str(inputs),
                       "--id", result["id"], "--serial", result["serial"],
                       "--source", str(source), "--digest", result["stencilSha256"]]
            plan = json.loads(subprocess.check_output(tool + ["plan"] + options))
            self.assertEqual(plan["archive_sha256"], result["archiveSha256"])
            self.assertEqual(list(target.iterdir()), [])
            applied = subprocess.check_output(tool + ["apply"] + options +
                                              ["--approve", plan["plan_sha256"]])
            self.assertTrue(json.loads(applied)["verified"])
            self.assertIn("sqlite3", (target / "tools/check_boundary.py").read_text())

    def test_invalid_token_is_an_auth_error(self):
        result = cli("search", {}, dict(os.environ, PROMARKER_TOKEN="not-a-token"))
        self.assertEqual(result["exitCode"], 3)
        self.assertNotIn("not-a-token", result["error"])

    def test_spring_boot_service(self):
        args = {"id": "/samples/springboot/spring-boot-service", "serial": "250101A",
                "inputs": dict(packageGroup="com.example", applicationId="sampleApp",
                               serviceId="userService", serviceName="ユーザーサービス",
                               eventId="get", eventName="取得", version="1.0",
                               author="mirelplatform", vendor="Open Source Community")}
        with tempfile.TemporaryDirectory() as temp:
            generated = cli("generate", args, dict(os.environ, PROMARKER_OUTPUT=temp))
            paths = [f["path"] for f in generated["data"]["files"]]
            self.assertEqual(len(paths), 8)
            self.assertTrue(all("/com/example/sampleApp/" in path for path in paths))
