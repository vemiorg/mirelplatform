import contextlib
from io import StringIO
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent / "starter"))
import preview


class PreviewTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name).resolve()
        self.draft = self.root / "draft"
        (self.draft / "files").mkdir(parents=True)
        (self.draft / "stencil-settings.yml").write_text("settings")
        (self.draft / "files/hello.ftl").write_text("hello")
        self.case = self.root / "case.json"
        self.case.write_text('{"name":"sample"}')
        self.argv = ["preview", str(self.draft), str(self.case)]
        self.url = "https://example.invalid/mipla2" + preview.API

    def test_confirm_binds_snapshot_inputs_and_destination(self):
        with patch.dict(os.environ, PROMARKER_AUTHOR_URL=self.url), patch.object(preview, "post") as post:
            with patch.object(sys, "argv", self.argv), contextlib.redirect_stdout(StringIO()) as out:
                preview.main()
            post.assert_not_called()
            args = self.argv + ["--confirm", json.loads(out.getvalue())["confirm"]]
            with patch.object(sys, "argv", args):
                os.environ["PROMARKER_AUTHOR_URL"] = self.url.replace("example.", "other.")
                with self.assertRaises(ValueError):
                    preview.main()
                os.environ["PROMARKER_AUTHOR_URL"] = self.url
                self.case.write_text("{}")
                with self.assertRaises(ValueError):
                    preview.main()
                self.case.write_text('{"name":"sample"}')
                (self.draft / "files/hello.ftl").write_text("different")
                with self.assertRaises(ValueError):
                    preview.main()
            post.assert_not_called()

    def test_strict_source(self):
        for file in [".env", "files/app.java", "files/.private.ftl"]:
            path = self.draft / file
            path.write_text("excluded")
            with self.assertRaises(ValueError):
                preview.snapshot(self.draft, self.case)
            path.unlink()
        (self.draft / "files/link.ftl").symlink_to(self.case)
        with self.assertRaises(ValueError):
            preview.snapshot(self.draft, self.case)

    def test_workbook_is_explicit_and_part_of_confirmation(self):
        book = self.root / "test.xlsx"
        book.write_bytes(b"PK\x03\x04example")
        selector = {"table": "sample"}
        self.case.write_text('{"nested":{"lines":[1,true,null]}}')
        with self.assertRaises(ValueError):
            preview.snapshot(self.draft, self.case)
        (self.draft / "schema.json").write_text("{}")
        raw, plan = preview.snapshot(self.draft, self.case)
        self.assertNotIn("workbook", json.loads(raw))
        self.assertIn("schema.json", plan["files"])
        with self.assertRaises(ValueError):
            preview.snapshot(self.draft, self.case, book)
        raw, first = preview.snapshot(self.draft, self.case, book, "table-v1", selector)
        self.assertEqual(preview.digest(book.read_bytes()), first["workbook"]["sha256"])
        self.assertNotIn(str(self.root), raw.decode())
        self.assertNotIn("sample", json.dumps(first))
        self.assertNotIn("content", first["workbook"])
        other = preview.snapshot(self.draft, self.case, book, "table-v1", {"table":"other"})[1]
        self.assertNotEqual(first["requestSha256"], other["requestSha256"])
        book.write_bytes(b"PK\x03\x04changed")
        changed = preview.snapshot(self.draft, self.case, book, "table-v1", selector)[1]
        self.assertNotEqual(first["requestSha256"], changed["requestSha256"])

    def test_diagnostics_never_print_input_values(self):
        with patch.dict(os.environ, PROMARKER_AUTHOR_TOKEN="test"), patch("http.client.HTTPSConnection") as http:
            response = http.return_value.getresponse.return_value
            response.status = 422
            response.read.return_value = json.dumps({
                "errors": ["invalid_inputs"],
                "data": {"diagnostics": [{"code":"type", "pointer":"/row", "cell":"Sheet!D5", "input":"secret"}]},
            }).encode()
            with self.assertRaisesRegex(ValueError, "Sheet!D5") as error:
                preview.post(self.url, b"{}")
            self.assertNotIn("secret", str(error.exception))

    def test_no_plaintext_credentials_or_redirects(self):
        for url in [self.url.replace("https:", "http:"),self.url.replace("example", "user@example"), self.url+"?k=v"]:
            with self.assertRaises(ValueError):
                preview.endpoint(url)
        with patch.dict(os.environ, PROMARKER_AUTHOR_TOKEN="test"), patch("http.client.HTTPSConnection") as http:
            response = http.return_value.getresponse.return_value
            response.status, response.read.return_value = 307, b""
            with self.assertRaises(ValueError):
                preview.post(self.url, b"{}")
            self.assertEqual(1, http.return_value.request.call_count)

    def test_verified_diff_without_application_writes(self):
        raw, plan = preview.snapshot(self.draft, self.case)
        self.assertEqual({"files","stencilSha256","inputs"}, set(json.loads(raw)))
        data = dict(plan, mode="draft", outputs={"case.json": "preview"},
                    files=[dict(path="case.json",sha256=preview.digest(b"preview"))])
        files = preview.verify(data, plan)
        report = preview.compare(files, self.draft / "files", self.root)
        self.assertEqual({"case.json":"added","hello.ftl":"removed"}, report["changes"])
        self.assertEqual(["case.json"], report["collisions"])
        self.assertEqual('{"name":"sample"}', self.case.read_text())
        for change in [dict(requestSha256="old"),dict(mode="published"),dict(outputs={"case.json":"bad"}),
                       dict(outputs={"../outside":"bad"}),dict(outputs={".git/config":"bad"})]:
            with self.assertRaises(ValueError):
                preview.verify(dict(data, **change), plan)


if __name__ == "__main__":
    unittest.main()
