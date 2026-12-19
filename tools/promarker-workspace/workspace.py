"""Review and install a ProMarker generation ZIP on a POSIX checkout."""
import argparse
from contextlib import contextmanager, ExitStack
from datetime import datetime, timezone
import difflib
import hashlib
import io
import json
import os
from pathlib import Path
import re
import stat
import sys
import unicodedata
import uuid
import zipfile
import zlib

LIMIT = 32 * 1024 * 1024
DIR = os.O_DIRECTORY | os.O_NOFOLLOW | os.O_RDONLY


def digest(data):
    return hashlib.sha256(data).hexdigest()


def encode(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, allow_nan=False).encode()


def bounded(path):
    with path.open("rb") as stream:
        data = stream.read(LIMIT + 1)
    if len(data) > LIMIT:
        raise ValueError("file too large")
    return data


def source_digest(source):
    """Fingerprint the complete revision tree, including dotfiles."""
    if source.is_symlink() or not source.is_dir():
        raise ValueError("expected stencil revision directory")
    files = {}

    def scan(folder):
        for child in folder.iterdir():
            if child.is_symlink():
                raise ValueError("source links are unsupported")
            if child.is_dir():
                scan(child)
            elif child.is_file():
                files[child.relative_to(source).as_posix()] = digest(bounded(child))
            else:
                raise ValueError("invalid source entry")

    scan(source)
    if "stencil-settings.yml" not in files:
        raise ValueError("missing stencil-settings.yml")
    return digest(encode(files))


def unpack(raw):
    """Accept exactly one wrapper directory. Never extract to disk."""
    outputs, paths, wrapper = {}, {}, None
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        infos = archive.infolist()
        if len(infos) > 512 or sum(i.file_size for i in infos) > LIMIT:
            raise ValueError("archive too large")
        for info in infos:
            parts = info.orig_filename.rstrip("/").split("/")
            if any(p in ("", ".", "..") or p.endswith((" ", ".")) or
                   any(c in ":\\" or unicodedata.category(c).startswith("C") for c in p)
                   for p in parts):
                raise ValueError("unsafe archive path")
            wrapper = wrapper or parts[0]
            kind = stat.S_IFMT(info.external_attr >> 16)
            if wrapper != parts[0] or kind not in (0, stat.S_IFREG, stat.S_IFDIR):
                raise ValueError("mixed roots or unsupported entry")
            if info.is_dir():
                continue
            if len(parts) < 2 or len(parts) > 65 or kind == stat.S_IFDIR:
                raise ValueError("expected wrapped files")
            path = "/".join(parts[1:])
            for i in range(1, len(parts)):
                key = unicodedata.normalize("NFKC", parts[i]).casefold()
                if key in (".git", ".promarker"):
                    raise ValueError("reserved path")
                prefix = "/".join(parts[1:i+1])
                alias = unicodedata.normalize("NFKC", prefix).casefold()
                entry = (prefix, i == len(parts)-1)
                if alias in paths and (paths[alias] != entry or entry[1]):
                    raise ValueError("duplicate or colliding paths")
                paths[alias] = entry
            outputs[path] = archive.read(info)
    if not outputs:
        raise ValueError("empty generation")
    return dict(sorted(outputs.items()))


@contextmanager
def parent(root, path, create=False):
    fd = os.dup(root)
    try:
        for part in path.split("/")[:-1]:
            try:
                if stat.S_ISLNK(os.stat(part, dir_fd=fd, follow_symlinks=False).st_mode):
                    raise ValueError(f"link in target: {part}")
                child = os.open(part, DIR, dir_fd=fd)
            except FileNotFoundError:
                if not create:
                    raise
                os.mkdir(part, 0o755, dir_fd=fd)
                child = os.open(part, DIR, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd, path.split("/")[-1]
    finally:
        os.close(fd)


def current(root, path):
    try:
        with parent(root, path) as (fd, name):
            mode = os.stat(name, dir_fd=fd, follow_symlinks=False).st_mode
            if stat.S_ISDIR(mode):
                raise IsADirectoryError(path)
            if not stat.S_ISREG(mode):
                raise ValueError(f"not a regular file: {path}")
            handle = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
            with os.fdopen(handle, "rb") as stream:
                data = stream.read(LIMIT + 1)
                if len(data) > LIMIT:
                    raise ValueError(f"target too large: {path}")
                return data
    except FileNotFoundError:
        return None


def difference(path, old, new):
    if len(old) + len(new) > 65536 or b"\0" in old + new:
        return None
    try:
        left, right = (b.decode("utf-8").splitlines(keepends=True) for b in (old, new))
    except UnicodeDecodeError:
        return None
    if len(left) + len(right) > 4000:
        return None
    lines = difflib.unified_diff(left, right, "a/" + path, "b/" + path)
    return "".join(s if s.endswith("\n") else s + "\n\\ No newline at end of file\n" for s in lines)


def plan(args, root, raw, outputs):
    supplied = bounded(args.inputs)
    if not isinstance(json.loads(supplied), dict):
        raise ValueError("inputs must be a JSON object")
    if not re.fullmatch("[a-f0-9]{64}", args.digest) or args.serial in ("", "*") or not args.id:
        raise ValueError("provide a pinned stencil and SHA-256")
    identity = os.fstat(root)
    result = dict(schema=1, root=str(args.root.resolve()), device=identity.st_dev,
                  inode=identity.st_ino, archive_sha256=digest(raw), source_checked=bool(args.source),
                  stencil=dict(id=args.id, serial=args.serial, sha256=args.digest),
                  inputs_sha256=digest(supplied), files=[])
    budget = LIMIT
    for path, data in outputs.items():
        try:
            old = current(root, path)
        except (IsADirectoryError, NotADirectoryError):
            result["files"].append(dict(path=path, action="conflict", reason="path type",
                                        sha256=digest(data), before_sha256=None, diff=None))
            continue
        budget -= len(old or b"")
        if budget < 0:
            raise ValueError("targets too large")
        action = "create" if old is None else "unchanged" if data == old else "conflict"
        result["files"].append(dict(path=path, action=action, sha256=digest(data),
                                    before_sha256=None if old is None else digest(old),
                                    diff="" if old == data else difference(path, old or b"", data)))
    result["plan_sha256"] = digest(encode(result))
    return result


def retract(fd, name, identity):
    try:
        if os.path.samestat(identity, os.stat(name, dir_fd=fd, follow_symlinks=False)):
            os.unlink(name, dir_fd=fd)
    except FileNotFoundError:
        pass


def create(stack, fd, name, data, mode, *, exact_mode=None):
    handle = os.open(name, os.O_CREAT | os.O_EXCL | os.O_WRONLY | os.O_NOFOLLOW, mode, dir_fd=fd)
    with os.fdopen(handle, "wb") as stream:
        stack.callback(retract, fd, name, os.fstat(handle))
        stream.write(data)
        stream.flush()
        if exact_mode is not None:
            os.fchmod(handle, exact_mode)
        os.fsync(handle)


def install(root, outputs, review):
    history = ".promarker/history/" + uuid.uuid4().hex + ".json"
    # Keep parent handles alive until all exclusive writes and readbacks succeed.
    with ExitStack() as handles, ExitStack() as rollback:
        logdir, name = handles.enter_context(parent(root, history, True))
        for item in review["files"]:
            if item["action"] == "create":
                path = item["path"]
                fd, leaf = handles.enter_context(parent(root, path, True))
                create(rollback, fd, leaf, outputs[path], 0o644)
        for path, expected in outputs.items():
            if current(root, path) != expected:
                raise ValueError(f"verification failed: {path}")
        receipt = dict(review, verified=True, applied_at=datetime.now(timezone.utc).isoformat(),
                       receipt=history)
        receipt["files"] = [{k: v for k, v in f.items() if k != "diff"} for f in review["files"]]
        create(rollback, logdir, name, encode(receipt) + b"\n", 0o600)
        rollback.pop_all()
        return receipt


def unique(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError("duplicate receipt key")
    return fields


def read_receipt(root, name):
    if not re.fullmatch(r"\.promarker/history/[0-9a-f]{32}\.json", name):
        raise ValueError("expected a receipt relative to the project root")
    data = current(root, name)
    if not data or len(data) > 4 * 1024 * 1024:
        raise ValueError("missing or oversized receipt")
    info = json.loads(data, object_pairs_hook=unique)
    identity = os.fstat(root)
    if (not isinstance(info, dict) or info.get("receipt") != name or info.get("verified") is not True
            or info.get("schema") not in (1, 2) or info.get("device") != identity.st_dev
            or info.get("inode") != identity.st_ino or not isinstance(info.get("stencil"), dict)):
        raise ValueError("invalid receipt or wrong checkout")
    ref = info["stencil"]
    if (not all(isinstance(ref.get(k), str) and ref[k] for k in ("id", "serial", "sha256"))
            or not re.fullmatch("[a-f0-9]{64}", ref["sha256"])):
        raise ValueError("invalid receipt pin")
    return info, digest(data)


def revision_request(root_path, receipt):
    root = os.open(root_path, DIR)
    try:
        ref = read_receipt(root, receipt)[0]["stencil"]
        return dict(id=ref["id"], serial=ref["serial"], pin=ref["sha256"])
    finally:
        os.close(root)


def initialize(args, root):
    templates = Path(__file__).resolve().parent / "templates"
    files = {".gitignore": b"/history/\n/runs/\n.env*\n"}
    if args.mode in ("consumer", "both"):
        files["project.json"] = b'{"version": 1, "profiles": {}}\n'
        files["consumer.md"] = bounded(templates / "consumer.md")
    if args.mode in ("author", "both"):
        for name in ("AGENTS.md", "README.md", "workflow.md"):
            files[name] = bounded(templates / name)
        for folder in ("rules", "patterns", "stencils", "tests"):
            files[folder + "/.gitkeep"] = b""
    identity = os.fstat(root)
    review = dict(operation="init", mode=args.mode, root=str(args.root.resolve()),
                  device=identity.st_dev, inode=identity.st_ino, files=[])
    outputs = {}
    for name, data in sorted(files.items()):
        path = ".promarker/" + name
        old = current(root, path)
        if old is None:
            outputs[path] = data
        # Never print an existing profile or a custom instruction file.
        action = "create" if old is None else "unchanged" if old == data else "preserve"
        review["files"].append(dict(path=path, action=action, sha256=digest(data),
            before_sha256=digest(old) if old is not None else None,
            diff=difference(path, b"", data) if old is None else None))
    review["plan_sha256"] = digest(encode(review))
    if args.approve is None:
        return review, 0
    if args.approve != review["plan_sha256"]:
        return {"error": "stale initialization plan"}, 1
    with ExitStack() as handles, ExitStack() as rollback:
        for path, data in outputs.items():
            fd, leaf = handles.enter_context(parent(root, path, True))
            create(rollback, fd, leaf, data, 0o644)
        for item in review["files"]:
            expected = item["before_sha256"] if item["action"] == "preserve" else item["sha256"]
            actual = current(root, item["path"])
            if actual is None or digest(actual) != expected:
                raise ValueError("initialization verification failed")
        rollback.pop_all()
    return dict(review, created=len(outputs), verified=True), 0


def run(args):
    if args.command in ("upgrade", "undo"):
        sys.dont_write_bytecode = True
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        import workspace_update
        return workspace_update.run(args)
    if args.command == "init":
        root = os.open(args.root, DIR)
        try:
            return initialize(args, root)
        finally:
            os.close(root)
    if args.command == "digest":
        return {"sha256": source_digest(args.source)}, 0
    if args.source and args.digest != source_digest(args.source):
        raise ValueError("stencil digest mismatch")
    raw = bounded(args.archive)
    outputs = unpack(raw)
    root = os.open(args.root, DIR)
    try:
        review = plan(args, root, raw, outputs)
        actions = {f["action"] for f in review["files"]}
        if args.command == "verify":
            ok = actions == {"unchanged"}
            return dict(review, verified=ok), int(not ok)
        if "conflict" in actions:
            return dict(review, error="conflict"), 1
        if args.command == "plan":
            return review, 0
        if args.approve != review["plan_sha256"]:
            return {"error": "approval missing or stale; plan again"}, 1
        return install(root, outputs, review), 0
    finally:
        os.close(root)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("digest").add_argument("source", type=Path)
    init = commands.add_parser("init", help="review a project scaffold or apply a reviewed plan")
    init.add_argument("--root", required=True, type=Path)
    init.add_argument("--mode", choices=("consumer","author","both"), required=True)
    init.add_argument("--approve")
    for action in ("plan", "apply", "verify", "upgrade", "undo"):
        sub = commands.add_parser(action)
        sub.add_argument("archive", type=Path)
        sub.add_argument("--root", required=True, type=Path)
        if action in ("upgrade", "undo"):
            sub.add_argument("--receipt", required=True)
            sub.add_argument("--previous", required=True, type=Path)
            sub.add_argument("--approve")
        if action == "undo":
            continue
        sub.add_argument("--inputs", required=True, type=Path)
        sub.add_argument("--source", type=Path)
        for key in ["id", "serial", "digest"]:
            sub.add_argument("--" + key, required=True)
        if action == "apply":
            sub.add_argument("--approve")
    try:
        result, code = run(parser.parse_args())
    except (ValueError, OSError, RuntimeError, KeyError, zipfile.BadZipFile, zlib.error) as exc:
        result, code = {"error": str(exc)}, 2
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return code


if __name__ == "__main__":
    raise SystemExit(main())
