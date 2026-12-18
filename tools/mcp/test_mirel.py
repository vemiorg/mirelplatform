import base64
import io
import json
import os
import sys
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import mirel


def artifact(revision, name="result/hello.txt"):
    buff = io.BytesIO()
    with zipfile.ZipFile(buff, "w") as zip_file:
        zip_file.writestr(name, b"hello")
    return dict(revision, archiveBase64=base64.b64encode(buff.getvalue()).decode(),
                archiveSha256=mirel.workspace.digest(buff.getvalue()), stencilSha256="a"*64,
                files=[{"path": "hello.txt", "sha256": mirel.workspace.digest(b"hello")}])


class ArchiveTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.args = {"id": "/sample", "serial": "261218A"}

    def test_reject_before_writing(self):
        for payload in [artifact(self.args, "result/../hello.txt"), dict(artifact(self.args), archiveSha256="b"*64),
                        dict(artifact(self.args), files=[]), dict(artifact(self.args), serial="261218B"),
                        dict(artifact(self.args), archiveBase64="!"), dict(artifact(self.args), id="/other")]:
            self.assertEqual(4, mirel.save_archive(payload, self.args, self.root)["exitCode"])
        self.assertFalse(list(self.root.iterdir()))

    def test_output_failure(self):
        with patch.object(tempfile, "NamedTemporaryFile", side_effect=PermissionError):
            self.assertEqual(5, mirel.save_archive(artifact(self.args), self.args, self.root)["exitCode"])

    def test_exclusive_local_files(self):
        for _ in range(2):
            result = mirel.save_archive(artifact(self.args), self.args, self.root)
            self.assertEqual(0, result["exitCode"])
            self.assertNotIn("archiveBase64", result["data"])
        self.assertEqual(2, len(list(self.root.glob("*.zip"))))


class ProjectTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.config = self.root / ".promarker/project.json"
        self.config.parent.mkdir()
        self.revision = {"id": "/team/example", "serial": "261218A"}
        self.profile = dict(self.revision, stencilSha256="a"*64, inputs={"name":"customer"})
        self.config.write_text(json.dumps({"version":1, "profiles":{"service":self.profile}}))

    def test_profile_resolves_defaults_without_allowing_a_different_revision(self):
        args, digest = mirel.profile_request(self.root, "service", "preview", {"inputs":{"name":"order"}})
        self.assertEqual(dict(self.revision, inputs={"name":"order"}), args)
        self.assertEqual("a"*64, digest)
        self.assertEqual(self.revision, mirel.profile_request(self.root, "service", "describe", {})[0])
        self.assertEqual(dict(self.revision, inputs={"name":"customer"}),
                         mirel.profile_request(self.root, "service", "generate", {})[0])
        for payload in [{"serial":"other"}, {"id":"/other"}, {"inputs":[]}, {"token":"private"}]:
            with self.assertRaises(ValueError):
                mirel.profile_request(self.root, "service", "generate", payload)
        with self.assertRaises(ValueError):
            mirel.profile_request(self.root, "missing", "generate", {})
        self.config.write_text(self.config.read_text().replace("a"*64, "wrong"))
        with self.assertRaises(ValueError):
            mirel.profile_request(self.root, "service", "generate", {})

    def test_mismatched_profile_cannot_write_an_otherwise_valid_archive(self):
        mismatched = dict(artifact(self.revision), stencilSha256="b"*64)
        for operation in ["preview", "generate"]:
            with patch.object(Path, "cwd", return_value=self.root), \
                 patch.dict(os.environ, MIREL_MCP_TOKEN="test", MIREL_MCP_URL="https://example.org/mcp",
                            PROMARKER_OUTPUT=str(self.root)), \
                 patch.object(sys, "argv", ["mirel.py", operation, "--profile", "service"]), \
                 patch.object(sys, "stdin", io.StringIO("{}")), \
                 patch.object(mirel, "invoke", return_value={"ok":True, "data":mismatched}):
                self.assertEqual(4, mirel.main()["exitCode"])
            self.assertFalse(list(self.root.glob("*.zip")))

    def test_profile_rejects_ambiguous_pins_and_links(self):
        original = self.config.read_text()
        for text in [original.replace('"serial":', '"serial": "261217A", "serial":'),
                     original.replace('"version": 1', '"version": true'),
                     original.replace('"version": 1', '"version": 1, "url": "https://example.org"')]:
            self.config.write_text(text)
            with self.subTest(text=text), self.assertRaises(ValueError):
                mirel.profile_request(self.root, "service", "generate", {})
        outside = self.root / "other.json"
        outside.write_text(original)
        self.config.unlink()
        self.config.symlink_to(outside)
        with self.assertRaises(ValueError):
            mirel.profile_request(self.root, "service", "generate", {})
