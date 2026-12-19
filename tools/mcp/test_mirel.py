import base64
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import mirel


class ArchiveTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.args = {"id": "/sample", "serial": "261218A"}

    def artifact(self, name="result/hello.txt"):
        buff = io.BytesIO()
        with zipfile.ZipFile(buff, "w") as zip_file:
            zip_file.writestr(name, b"hello")
        return dict(self.args, archiveBase64=base64.b64encode(buff.getvalue()).decode(),
                    archiveSha256=mirel.workspace.digest(buff.getvalue()), stencilSha256="a"*64,
                    files=[{"path": "hello.txt", "sha256": mirel.workspace.digest(b"hello")}])

    def test_reject_before_writing(self):
        for payload in [self.artifact("result/../hello.txt"), dict(self.artifact(), archiveSha256="b"*64),
                        dict(self.artifact(), files=[]), dict(self.artifact(), serial="261218B"),
                        dict(self.artifact(), archiveBase64="!"), dict(self.artifact(), id="/other")]:
            self.assertEqual(4, mirel.save_archive(payload, self.args, self.root)["exitCode"])
        self.assertFalse(list(self.root.iterdir()))

    def test_output_failure(self):
        with patch.object(tempfile, "NamedTemporaryFile", side_effect=PermissionError):
            self.assertEqual(5, mirel.save_archive(self.artifact(), self.args, self.root)["exitCode"])

    def test_exclusive_local_files(self):
        for _ in range(2):
            result = mirel.save_archive(self.artifact(), self.args, self.root)
            self.assertEqual(0, result["exitCode"])
            self.assertNotIn("archiveBase64", result["data"])
        self.assertEqual(2, len(list(self.root.glob("*.zip"))))

    def test_structured_preview_must_match_before_writing(self):
        payload = dict(self.artifact(), pin="a" * 64)
        args = dict(self.args, pin=payload["pin"], previewFiles=payload["files"])
        for bad in [dict(args, pin="b" * 64), dict(args, previewFiles=[]), self.args | {"pin": payload["pin"]}]:
            self.assertEqual(4, mirel.save_archive(payload, bad, self.root)["exitCode"])
        self.assertFalse(list(self.root.iterdir()))
        self.assertEqual(0, mirel.save_archive(payload, args, self.root)["exitCode"])

    def test_workbook_must_be_explicit_local_file(self):
        import contextlib
        with contextlib.chdir(self.root):
            raw = b"PK\x03\x04original"
            Path("ledger.xlsx").write_bytes(raw)
            Path("lfs.xlsx").write_text("version https://git-lfs.github.com/spec/v1")
            Path("other.xlsx").symlink_to("ledger.xlsx")
            Path("alias").symlink_to(".", target_is_directory=True)
            for invalid in ["../ledger.xlsx", str(self.root / "ledger.xlsx"), "lfs.xlsx",
                            "other.xlsx", "alias/ledger.xlsx", "ledger.xlsm", "missing.xlsx"]:
                with self.assertRaises(ValueError):
                    mirel.read_workbook(invalid)
            with patch.object(mirel.subprocess, "run") as status, patch("sys.stderr", new_callable=io.StringIO) as err:
                status.return_value.returncode = 0
                status.return_value.stdout = b" M ledger.xlsx"
                self.assertEqual(raw, mirel.read_workbook("ledger.xlsx"))
                self.assertIn("local changes", err.getvalue())
                self.assertNotIn("ledger.xlsx", err.getvalue())

    def test_ambiguous_json_rejected_locally(self):
        import os
        with patch.dict(os.environ, MIREL_MCP_URL="https://mcp.example/mcp", MIREL_MCP_TOKEN="test"), \
                patch("sys.argv", ["mirel.py","validate"]), patch.object(mirel,"invoke") as invoke:
            for raw in ['{"inputs":{"a":false,"a":0}}', '{"inputs":{"n":NaN}}', '{"inputs":{"n":1e400}}']:
                with patch("sys.stdin", io.StringIO(raw)):
                    self.assertEqual(2, mirel.main()["exitCode"])
            invoke.assert_not_called()
