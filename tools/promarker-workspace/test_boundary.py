"""Run the checker with a separate trusted base and candidate checkout."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SAMPLE = (Path(__file__).resolve().parents[2] / "backend/src/main/resources/promarker"
          / "stencil/samples/samples/python-boundary/261218A/files/tools/check_boundary.py.ftl")


class BoundaryTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.policy = Path(temp.name) / "policy"
        self.repo = Path(temp.name) / "candidate"
        self.script = self.policy / "tools/check_boundary.py"
        self.script.parent.mkdir(parents=True)
        source = os.getenv("PROMARKER_CHECKER")
        text = Path(source).read_text() if source else SAMPLE.read_text().replace("${forbidden}", "sqlite3")
        self.script.write_text(text)
        self.file = self.repo / "domain/service.py"
        self.file.parent.mkdir(parents=True)
        self.entry = dict(path="domain/service.py", statement="import sqlite3", reason="legacy migration",
                          reviewer="team-lead", ticket="EX-1", expires="2099-01-01")

    def exceptions(self, entries, root=None):
        path = (root or self.policy) / ".github/boundary-exceptions.json"
        path.parent.mkdir(exist_ok=True)
        path.write_text(json.dumps(entries))

    def check(self, code):
        p = subprocess.run([sys.executable, "-I", str(self.script)], cwd=self.repo,
                           text=True, capture_output=True)
        self.assertEqual(p.returncode, code, p.stdout + p.stderr)
        return p.stdout + p.stderr

    def test_business_code_is_parsed_without_execution(self):
        self.file.write_text("import sqlite30\nraise RuntimeError('do not execute')")
        self.assertIn("checked 1", self.check(0))

    def test_import_forms_and_nested_paths(self):
        nested = self.repo / "domain/sub/model.py"
        nested.parent.mkdir()
        for statement in ["import sys, sqlite3 as db", "from sqlite3.dbapi2 import connect",
                          "def run():\n    import sqlite3"]:
            nested.write_text(statement)
            self.assertIn("domain/sub/model.py:", self.check(1))

    def test_candidate_cannot_approve_itself(self):
        self.exceptions([self.entry], self.repo)
        self.file.write_text("import sqlite3")
        self.assertIn("forbidden", self.check(1))

    def test_approved_exception_is_auditable_and_limited_to_one_occurrence(self):
        self.exceptions([self.entry])
        self.file.write_text("import sqlite3")
        result = self.check(0)
        for value in ["team-lead", "EX-1", "legacy migration"]:
            self.assertIn(value, result)
        self.file.write_text("import sqlite3\nimport sqlite3")
        self.assertIn("forbidden", self.check(1))

    def test_other_statement_or_path_not_approved(self):
        self.exceptions([self.entry])
        self.file.write_text("from sqlite3 import connect")
        self.check(1)
        self.file.unlink()
        (self.repo / "domain/other.py").write_text("import sqlite3")
        self.check(1)

    def test_invalid_exception_rejected(self):
        self.file.write_text("import sqlite3")
        for patch in [dict(reason=" "), dict(reviewer=""), dict(expires="2000-01-01"),
                      dict(expires="never"), dict(ticket=""), dict(path="../file.py")]:
            self.exceptions([{**self.entry, **patch}])
            self.check(2)
        self.exceptions([self.entry, self.entry])
        self.check(2)

    def test_missing_domain_empty_domain_syntax_and_links_fail_closed(self):
        self.check(2)
        self.file.parent.rmdir()
        self.check(2)
        self.file.parent.mkdir()
        self.file.write_text("if:")
        self.check(2)
        self.file.unlink()
        self.file.symlink_to(self.script)
        self.check(2)

    def test_expired_exception_does_not_block_removing_dependency(self):
        self.exceptions([{**self.entry, "expires": "2000-01-01"}])
        self.file.write_text("def total(values): return sum(values)")
        self.check(0)

    def test_invalid_candidate_approval_cannot_land(self):
        self.file.write_text("pass")
        self.exceptions([{**self.entry, "reason": ""}], self.repo)
        self.check(2)
