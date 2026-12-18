"""Inspect the current checkout with rules from the checker's own checkout."""
import ast
from datetime import date, datetime, timezone
import json
import os
from pathlib import Path
import sys

BLOCKED = "${forbidden}"
POLICY = Path(__file__).resolve().parents[1] / ".github/boundary-exceptions.json"
FIELDS = {"path", "statement", "reason", "reviewer", "ticket", "expires"}


def approvals(source, *, proposed=False):
    if source.parent.is_symlink() or source.is_symlink():
        raise ValueError("links not allowed in exception path")
    if not source.exists():
        return {}
    records = json.loads(source.read_text(encoding="utf-8"))
    if not isinstance(records, list):
        raise ValueError("exceptions must be an array")
    allowed = {}
    for record in records:
        if not isinstance(record, dict) or set(record) != FIELDS or not all(
            isinstance(v, str) and v.strip() for v in record.values()
        ):
            raise ValueError("invalid approval fields")
        path = record["path"]
        if not path.startswith("domain/") or not path.endswith(".py") or ".." in Path(path).parts:
            raise ValueError("invalid exception path")
        expires = date.fromisoformat(record["expires"])
        if proposed and expires < datetime.now(timezone.utc).date():
            raise ValueError(f"expired approval for {path}")
        key = (path, record["statement"])
        if key in allowed:
            raise ValueError(f"duplicate approval for {path}")
        allowed[key] = record
    return allowed


def fail(error):
    raise error


def sources():
    root = Path("domain")
    if root.is_symlink() or not root.is_dir():
        raise ValueError("domain/ directory required")
    for directory, folders, files in os.walk(root, onerror=fail):
        for name in sorted(folders + files):
            path = Path(directory) / name
            if path.is_symlink():
                raise ValueError(f"links not allowed: {path}")
            if name.endswith(".py") and path.is_file():
                yield path


def forbidden(node):
    if isinstance(node, ast.Import):
        return any(alias.name.split(".")[0] == BLOCKED for alias in node.names)
    return (isinstance(node, ast.ImportFrom) and node.level == 0
            and (node.module or "").split(".")[0] == BLOCKED)


def check():
    # Check proposed entries for validity, but never grant permissions from them.
    approvals(Path(".github/boundary-exceptions.json"), proposed=True)
    allowed = approvals(POLICY)
    files = sorted(sources())
    if not files:
        raise ValueError("no Python sources under domain/")
    violations = 0
    for path in files:
        text = path.read_text(encoding="utf-8")
        tree = ast.parse(text, filename=str(path))
        for node in ast.walk(tree):
            if not forbidden(node):
                continue
            key = (path.as_posix(), ast.get_source_segment(text, node))
            record = allowed.pop(key, None)
            if record and date.fromisoformat(record["expires"]) < datetime.now(timezone.utc).date():
                raise ValueError(f"expired approval for {path}")
            if record is None:
                print(f"{path}:{node.lineno}: forbidden import {BLOCKED}", file=sys.stderr)
                violations += 1
            else:
                print("approved", node.lineno, json.dumps(record, ensure_ascii=False))
    print(f"checked {len(files)} files, {violations} violations")
    return int(violations > 0)


if __name__ == "__main__":
    try:
        sys.exit(check())
    except (OSError, SyntaxError, ValueError) as exc:
        print(f"boundary check failed: {exc}", file=sys.stderr)
        sys.exit(2)
