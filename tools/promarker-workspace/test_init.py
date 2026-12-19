import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

CLI = Path(__file__).resolve().with_name("workspace.py")


class InitTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.project = self.root / ".promarker"

    def init(self, mode, approve=None, code=0):
        args = [sys.executable,"-I",str(CLI),"init","--mode",mode,"--root",str(self.root)]
        if approve is not None:
            args += ["--approve",approve]
        run = subprocess.run(args, capture_output=True, text=True)
        self.assertEqual(run.returncode,code,run.stdout + run.stderr)
        self.assertNotIn("PRIVATE",run.stdout)
        return json.loads(run.stdout)

    def apply(self, mode):
        return self.init(mode,self.init(mode)["plan_sha256"])

    def test_consumer_then_author(self):
        plan = self.init("consumer")
        self.assertFalse(self.project.exists())
        self.init("author",plan["plan_sha256"],1)
        self.assertFalse(self.project.exists())
        self.init("consumer",plan["plan_sha256"])
        self.assertEqual(json.loads((self.project/"project.json").read_text()),{"version":1,"profiles":{}})
        self.assertFalse((self.project/"AGENTS.md").exists())
        self.apply("author")
        for name in ("rules","patterns","tests","stencils"):
            self.assertTrue((self.project/name).is_dir())
        self.assertEqual(self.apply("both")["created"],0)
        self.assertFalse((self.root/"AGENTS.md").exists())

    def test_existing_settings_and_history_are_preserved(self):
        (self.project/"history").mkdir(parents=True)
        for path in ["project.json","history/log","AGENTS.md",".gitignore","workflow.md"]:
            (self.project/path).write_text("PRIVATE")
        report = self.apply("both")
        self.assertEqual(sum(x["action"]=="preserve" for x in report["files"]),4)
        for path in ["project.json","history/log","AGENTS.md",".gitignore","workflow.md"]:
            self.assertEqual((self.project/path).read_text(),"PRIVATE")

    def test_changed_target_invalidates_plan(self):
        plan = self.init("both")
        self.project.mkdir()
        (self.project/"project.json").write_text("PRIVATE")
        self.init("both",plan["plan_sha256"],1)
        self.assertEqual(len(list(self.project.iterdir())),1)

    def test_author_only_and_links(self):
        self.project.symlink_to(self.root)
        self.init("both",code=2)
        self.project.unlink()
        self.apply("author")
        self.assertFalse((self.project/"project.json").exists())
        self.assertIn("/history/",(self.project/".gitignore").read_text())
