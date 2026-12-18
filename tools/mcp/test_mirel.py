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
