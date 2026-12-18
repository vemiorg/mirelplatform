import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

CLI = Path(__file__).with_name("workspace.py").resolve()


class WorkspaceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name).resolve()
        self.repo = self.base / "repo"
        self.repo.mkdir()
        self.inputs = self.base / "inputs.json"
        self.inputs.write_text('{"name":"private value"}')
        self.archive({"out/AGENTS.md": "new\n", "out/日本語/a.txt": "hello"})

    def archive(self, entries):
        with zipfile.ZipFile(self.base / "result.zip", "w") as z:
            for name, data in entries.items():
                z.writestr(name, data)

    def cli(self, action="plan", *args, code=0):
        p = subprocess.run([sys.executable, "-I", str(CLI), action, "result.zip",
                            "--root", "repo", "--id", "/workspace/python",
                            "--serial", "261218B", "--digest", "a"*64,
                            "--inputs", "inputs.json", *args],
                           cwd=self.base, capture_output=True, text=True)
        self.assertEqual(p.returncode, code, p.stderr + p.stdout)
        self.assertNotIn("private value", p.stdout)
        return json.loads(p.stdout)

    def test_plan_does_not_write_and_apply_records_verified_files(self):
        plan = self.cli()
        self.assertEqual(list(self.repo.iterdir()), [])
        self.assertEqual(plan, self.cli())
        self.assertEqual([f["action"] for f in plan["files"]], ["create", "create"])
        self.assertIn("+new", plan["files"][0]["diff"])
        result = self.cli("apply", "--approve", plan["plan_sha256"])
        self.assertEqual((self.repo / "日本語/a.txt").read_bytes(), b"hello")
        self.assertEqual((self.repo / "AGENTS.md").read_bytes(), b"new\n")
        receipt = json.loads((self.repo / result["receipt"]).read_text())
        self.assertEqual(receipt["plan_sha256"], plan["plan_sha256"])
        self.assertEqual(receipt["stencil"]["serial"], "261218B")
        self.assertEqual(receipt["inputs_sha256"], hashlib.sha256(self.inputs.read_bytes()).hexdigest())
        self.assertTrue(receipt["verified"])
        self.assertNotIn("diff", receipt["files"][0])
        self.assertEqual([f["action"] for f in self.cli()["files"]], ["unchanged"]*2)
        self.cli("verify")
        (self.repo / "AGENTS.md").write_text("drift")
        self.cli("verify", code=1)

    def test_one_conflict_blocks_entire_batch(self):
        path = self.repo / "AGENTS.md"
        path.write_text("existing\n")
        plan = self.cli(code=1)
        self.assertEqual(plan["files"][0]["action"], "conflict")
        self.assertIn("-existing", plan["files"][0]["diff"])
        self.cli("apply", "--approve", plan["plan_sha256"], code=1)
        self.assertEqual(list(self.repo.iterdir()), [path])
        self.assertEqual(path.read_text(), "existing\n")

    def test_recheck_even_if_new_file_matches(self):
        plan = self.cli()
        (self.repo / "AGENTS.md").write_text("new\n")
        self.cli("apply", "--approve", plan["plan_sha256"], code=1)
        self.assertFalse((self.repo / "日本語").exists())

    def test_pin_archive_inputs_and_root(self):
        plan = self.cli()
        for change in ("root", "inputs", "archive"):
            with self.subTest(change=change):
                if change == "root":
                    self.repo.rename(self.base / "old")
                    self.repo.mkdir()
                elif change == "inputs":
                    self.inputs.write_text("{}")
                else:
                    self.archive({"out/new": "changed"})
                self.cli("apply", "--approve", plan["plan_sha256"], code=1)
                self.assertEqual(list(self.repo.iterdir()), [])
                plan = self.cli()

    def test_reject_unsafe_or_ambiguous_paths(self):
        for bad in ["../x", "out/../x", "/tmp/x", "out/a\\b", "out/.Git/config",
                    "out/.promarker/file", "out/a:b", "out//x", "other/file",
                    "out/agents.md", "out/AGENTS.md/sub", "out/a\nx"]:
            with self.subTest(path=bad):
                self.archive({"out/AGENTS.md": "ok", bad: "bad"})
                self.cli(code=2)
        self.assertEqual(list(self.repo.iterdir()), [])

    def test_reject_symlink_directory_and_history(self):
        (self.repo / "日本語").symlink_to(self.base)
        self.cli(code=2)
        (self.repo / "日本語").unlink()
        plan = self.cli()
        (self.repo / ".promarker").symlink_to(self.base)
        self.cli("apply", "--approve", plan["plan_sha256"], code=2)
        self.assertFalse((self.repo / "AGENTS.md").exists())

    def test_binary_diff_is_not_printed(self):
        self.archive({"out/icon": b"\xff\0"})
        plan = self.cli()
        self.assertIsNone(plan["files"][0]["diff"])
        self.cli("apply", "--approve", plan["plan_sha256"])
        self.assertEqual((self.repo / "icon").read_bytes(), b"\xff\0")

    def test_empty_archive_is_invalid(self):
        self.archive({})
        self.cli(code=2)

    def test_reject_missing_approval(self):
        self.cli("apply", code=1)
        self.assertEqual(list(self.repo.iterdir()), [])

    def test_source_digest_can_be_calculated_and_checked(self):
        src = self.base / "stencil"
        src.mkdir()
        (src / "stencil-settings.yml").write_text("stencil: {}")
        (src / "files").mkdir()
        template = src / "files" / "a.ftl"
        template.write_text("v1")
        cmd = [sys.executable, "-I", str(CLI), "digest", str(src)]
        value = json.loads(subprocess.check_output(cmd))["sha256"]
        plan = self.cli("plan", "--source", str(src), "--digest", value)
        template.write_text("v2")
        self.cli("apply", "--source", str(src), "--digest", value,
                 "--approve", plan["plan_sha256"], code=2)
        self.assertEqual(list(self.repo.iterdir()), [])

    def test_changed_existing_file_invalidates_approval(self):
        path = self.repo / "AGENTS.md"
        path.write_text("new\n")
        plan = self.cli()
        path.write_text("local changes")
        self.cli("apply", "--approve", plan["plan_sha256"], code=1)
        self.assertFalse((self.repo / "日本語").exists())
        self.assertEqual(path.read_text(), "local changes")

    def test_reject_link_in_archive(self):
        entry = zipfile.ZipInfo("out/link")
        entry.external_attr = 0o120777 << 16
        self.archive({entry: "../outside"})
        self.cli(code=2)

    def test_rollback_on_late_write_failure(self):
        self.archive({"out/a": "early", "out/z/" + "x"*256: "late"})
        plan = self.cli()
        self.cli("apply", "--approve", plan["plan_sha256"], code=2)
        self.assertFalse((self.repo / "a").exists())
        self.assertEqual(list(self.repo.rglob("*.json")), [])

    def test_directory_conflict_reports_other_files_without_writing(self):
        (self.repo / "AGENTS.md").mkdir()
        plan = self.cli(code=1)
        self.assertEqual([f["action"] for f in plan["files"]], ["conflict", "create"])
        self.assertIsNone(plan["files"][0]["diff"])
        self.cli("apply", "--approve", plan["plan_sha256"], code=1)
        self.assertFalse((self.repo / "日本語").exists())

    def test_parent_file_blocks_children(self):
        (self.repo / "日本語").write_text("local")
        plan = self.cli(code=1)
        self.assertEqual(plan["files"][1]["action"], "conflict")
        self.assertFalse((self.repo / "AGENTS.md").exists())
