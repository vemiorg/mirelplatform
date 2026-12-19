import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

CLI = Path(__file__).resolve().with_name("workspace.py")


class UpdateTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name).resolve()
        self.root = self.base / "project"
        self.root.mkdir()
        (self.base/"input.json").write_text('{"name":"private input"}')
        self.archive("old.zip", {"a":"one","b":"remove me","c":"unchanged"})
        self.archive("new.zip", {"a":"two","added":"new","c":"unchanged"})
        self.common = ["--root","project"]
        self.initial = ["old.zip","--id","/test","--serial","261219A","--digest","a"*64,"--inputs","input.json"]
        self.next = ["new.zip","--id","/test","--serial","261219B","--digest","b"*64,"--inputs","input.json"]

    def archive(self, path, files):
        with zipfile.ZipFile(self.base/path, "w") as archive:
            for name, data in files.items():
                archive.writestr("generated/"+name,data)

    def call(self, op, args, code=0, approval=None):
        cmd = [sys.executable,"-I",str(CLI),op,*self.common,*args]
        if approval is not None:
            cmd += ["--approve",approval]
        run = subprocess.run(cmd,cwd=self.base,capture_output=True,text=True)
        self.assertEqual(code,run.returncode,run.stdout+run.stderr)
        self.assertNotIn("private input",run.stdout)
        return json.loads(run.stdout)

    def install(self):
        plan = self.call("plan",self.initial)
        self.original = self.call("apply",self.initial,approval=plan["plan_sha256"])
        self.args = self.next + ["--previous","old.zip","--receipt",self.original["receipt"]]

    def upgrade(self):
        plan = self.call("upgrade",self.args)
        receipt = self.call("upgrade",self.args,approval=plan["plan_sha256"])
        self.undo = ["new.zip","--previous","old.zip","--receipt",receipt["receipt"]]
        return receipt

    def actions(self, report):
        return {row["path"]:row["action"] for row in report["files"]}

    def test_update_and_undo_preserve_local_only_edit_and_permissions(self):
        self.install()
        (self.root/"a").chmod(0o755)
        (self.root/"b").chmod(0o640)
        (self.root/"c").write_text("manual")
        report = self.call("upgrade",self.args)
        self.assertEqual(self.actions(report),dict(a="replace",b="remove",c="keep_local",added="create"))
        self.assertEqual((self.root/"a").read_text(),"one")
        self.assertFalse((self.root/"added").exists())
        receipt = self.upgrade()
        self.assertTrue(receipt["verified"])
        self.assertNotIn("manual",json.dumps(receipt))
        self.assertNotIn("generated_diff",json.dumps(receipt))
        self.assertEqual((self.root/"a").read_text(),"two")
        self.assertEqual((self.root/"a").stat().st_mode & 0o777,0o755)
        self.assertFalse((self.root/"b").exists())
        self.assertEqual((self.root/"added").read_text(),"new")
        self.assertEqual((self.root/"c").read_text(),"manual")
        self.call("upgrade",self.args,code=2)
        plan = self.call("undo",self.undo)
        restored = self.call("undo",self.undo,approval=plan["plan_sha256"])
        self.assertEqual(restored["stencil"],self.original["stencil"])
        self.assertEqual((self.root/"a").read_text(),"one")
        self.assertEqual((self.root/"b").read_text(),"remove me")
        self.assertEqual((self.root/"b").stat().st_mode & 0o777,0o640)
        self.assertEqual((self.root/"c").read_text(),"manual")
        self.assertFalse((self.root/"added").exists())
        self.call("undo",self.undo,code=2)
        self.args[-1] = restored["receipt"]
        self.upgrade()

    def test_three_way_conflict_blocks_entire_update(self):
        self.install()
        (self.root/"a").write_text("manual")
        plan = self.call("upgrade",self.args,1)
        a = plan["files"][0]
        self.assertEqual(a["action"],"conflict")
        self.assertIn("+manual",a["local_diff"])
        self.assertIn("+two",a["generated_diff"])
        self.call("upgrade",self.args,1,plan["plan_sha256"])
        self.assertTrue((self.root/"b").exists())
        self.assertFalse((self.root/"added").exists())

    def test_edited_deleted_and_preexisting_paths_block_overwrite(self):
        (self.root/"a").write_text("one")
        self.install()
        (self.root/"b").write_text("manual")
        (self.root/"added").write_text("mine")
        self.assertEqual(self.actions(self.call("upgrade",self.args,1)),
            dict(a="conflict",b="conflict",added="conflict",c="unchanged"))
        (self.root/"a").unlink()
        self.assertEqual(self.actions(self.call("upgrade",self.args,1))["a"],"conflict")

    def test_already_matching_addition_is_not_owned_or_removed_by_undo(self):
        self.install()
        (self.root/"added").write_text("new")
        receipt = self.upgrade()
        entry = next(f for f in receipt["files"] if f["path"]=="added")
        self.assertFalse(entry["owned"])
        self.assertEqual(entry["action"],"already_applied")
        plan = self.call("undo",self.undo)
        self.call("undo",self.undo,approval=plan["plan_sha256"])
        self.assertEqual((self.root/"added").read_text(),"new")

    def test_undo_conflict_after_hand_edit(self):
        self.install()
        self.upgrade()
        plan = self.call("undo",self.undo)
        (self.root/"a").write_text("handwritten")
        (self.root/"b").write_text("mine")
        (self.root/"added").write_text("edited")
        result = self.call("undo",self.undo,1,plan["plan_sha256"])
        self.assertEqual(self.actions(result),dict(a="conflict",b="conflict",added="conflict",c="unchanged"))
        self.assertEqual((self.root/"added").read_text(),"edited")

    def test_new_inputs_or_new_target_invalidate_approval(self):
        self.install()
        plan = self.call("upgrade",self.args)
        (self.base/"input.json").write_text("{}")
        self.call("upgrade",self.args,1,plan["plan_sha256"])
        plan = self.call("upgrade",self.args)
        (self.root/"c").write_text("manual")
        self.call("upgrade",self.args,1,plan["plan_sha256"])
        self.assertEqual((self.root/"a").read_text(),"one")

    def test_archive_identity_and_history_path(self):
        self.install()
        self.call("upgrade",self.args+["--id","/other"],2)
        self.call("upgrade",self.args+["--serial","261219A"],2)
        self.call("upgrade",self.args+["--receipt","../other"],2)
        self.call("upgrade",self.args+["--previous","new.zip"],2)
        path = self.root/self.original["receipt"]
        self.original["files"][0]["sha256"] = "0"*64
        path.write_text(json.dumps(self.original))
        self.call("upgrade",self.args,2)

    def test_link_and_cross_archive_alias_rejected(self):
        self.install()
        self.archive("new.zip",{"A":"alias"})
        self.call("upgrade",self.args,2)
        self.archive("new.zip",{"a":"new"})
        (self.root/"a").unlink()
        (self.root/"a").symlink_to(self.base/"input.json")
        self.call("upgrade",self.args,2)

    def test_late_failure_restores_changed_and_removed_files(self):
        self.install()
        # Simulate an I/O failure when all three changes have already been written.
        self.archive("new.zip",{"a":"two","z":"extra"})
        plan = self.call("upgrade",self.args)
        from unittest.mock import patch
        import argparse
        import workspace_update
        args = argparse.Namespace(command="upgrade",root=self.root,archive=self.base/"new.zip",
            previous=self.base/"old.zip",receipt=self.original["receipt"],approve=plan["plan_sha256"],
            inputs=self.base/"input.json",source=None,id="/test",serial="261219B",digest="b"*64)
        real = workspace_update.create
        def fail(*values, **kwargs):
            if values[2].endswith(".json"):
                raise OSError("write failed")
            return real(*values,**kwargs)
        with patch.object(workspace_update,"create",side_effect=fail), self.assertRaises(OSError):
            workspace_update.run(args)
        self.assertEqual((self.root/"a").read_text(),"one")
        self.assertEqual((self.root/"b").read_text(),"remove me")
        self.assertFalse((self.root/"z").exists())
        self.assertFalse(list(self.root.glob(".promarker-backup-*")))
        self.assertEqual(len(list((self.root/".promarker/history").iterdir())),1)
