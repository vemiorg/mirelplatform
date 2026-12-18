import ast
from pathlib import Path

blocked = "${forbidden}"
files = sorted(Path("domain").rglob("*.py"))
if not files:
    raise SystemExit("domain/ に検査対象がありません")
errors = []
for path in files:
    for node in ast.walk(ast.parse(path.read_text(encoding="utf-8"), filename=str(path))):
        names = []
        if isinstance(node, ast.Import):
            names = [alias.name for alias in node.names]
        elif isinstance(node, ast.ImportFrom) and node.level == 0 and node.module:
            names = [node.module]
        if any(name.split(".")[0] == blocked for name in names):
            errors.append(f"{path}:{node.lineno}: forbidden import {blocked}")
if errors:
    raise SystemExit("\n".join(errors))
print(f"checked {len(files)} files")
