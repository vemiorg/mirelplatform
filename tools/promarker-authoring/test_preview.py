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

    def test_submission_bound_to_reviewed_output_and_request(self):
        raw, plan = preview.snapshot(self.draft, self.case)
        args = self.argv + ["--submit", "--source-ref", "org/repo@" + "a"*40, "--tenant", "team",
                            "--serial", "261219A", "--reviewed-request", plan["requestSha256"],
                            "--reviewed-output", "b"*64]
        with patch.dict(os.environ, PROMARKER_AUTHOR_URL=self.url), patch.object(preview, "post") as post:
            with patch.object(sys, "argv", args), contextlib.redirect_stdout(StringIO()) as out:
                preview.main()
            post.assert_not_called()
            planned = json.loads(out.getvalue())
            self.assertTrue(planned["endpoint"].endswith("/drafts"))
            confirm = ["--confirm", planned["confirm"]]
            with patch.object(sys, "argv", args[:-1] + ["c"*64] + confirm), self.assertRaises(ValueError):
                preview.main()
            post.assert_not_called()
            post.return_value = dict(planned["submission"], mode="submitted", id="/demo", replayed=False)
            with patch.object(sys, "argv", args + confirm), contextlib.redirect_stdout(StringIO()):
                preview.main()
            post.assert_called_once_with(self.url, raw, planned["submission"])
            post.return_value["serial"] = "261219B"
            with self.assertRaises(ValueError):
                preview.submit(self.url, raw, planned["submission"])
            self.case.write_text("{}")
            with patch.object(sys, "argv", args + confirm), self.assertRaises(ValueError):
                preview.main()

    def test_submission_transport_and_replay(self):
        raw, plan = preview.snapshot(self.draft,self.case)
        proposal = preview.submission(plan,"team","org/repo@"+"c"*40,"261219A",plan["requestSha256"],"b"*64)
        with patch.dict(os.environ,PROMARKER_AUTHOR_TOKEN="test"), patch("http.client.HTTPSConnection") as http:
            response = http.return_value.getresponse.return_value
            response.status = 200
            response.read.return_value = json.dumps(dict(data=dict(proposal,mode="submitted",id="/demo",replayed=True))).encode()
            self.assertTrue(preview.submit(self.url,raw,proposal)["replayed"])
            method,path,body,headers = http.return_value.request.call_args.args
            self.assertEqual((method,path,body),("POST","/mipla2/apps/mste/authoring/drafts",raw))
            self.assertEqual(headers["X-Tenant-ID"],"team")
            self.assertEqual(headers["X-ProMarker-Request"],preview.digest(body))
            self.assertEqual(headers["X-ProMarker-Output"],"b"*64)
            self.assertEqual(headers["Accept"],"application/json")
            response.status = 409
            with self.assertRaisesRegex(ValueError,"409"):
                preview.submit(self.url,raw,proposal)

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
