"""Three-way updates. Only paths created by the selected generation can be replaced."""
from contextlib import ExitStack
from datetime import datetime, timezone
import fcntl
import json
import os
import re
import stat
import unicodedata
import uuid

from workspace import (DIR, LIMIT, bounded, create, current, difference, digest, encode, parent,
                       read_receipt, retract, source_digest, unpack)


def sha(data):
    return None if data is None else digest(data)


def child(receipt):
    # One successor per receipt. Undo is another entry, never deletion of an audit record.
    return ".promarker/history/" + digest(receipt.encode())[:32] + ".json"


def manifest(receipt, raw, files):
    if receipt.get("archive_sha256") != digest(raw):
        raise ValueError("archive does not match the receipt")
    entries = receipt.get("files")
    if not isinstance(entries, list) or len(entries) > 1024:
        raise ValueError("invalid history")
    items = {}
    for row in entries:
        if not isinstance(row, dict) or not isinstance(row.get("path"), str) or row["path"] in items:
            raise ValueError("invalid history entry")
        items[row["path"]] = row
    if {p: row.get("sha256") for p, row in items.items() if row.get("sha256") is not None} != {
            p: digest(data) for p, data in files.items()}:
        raise ValueError("archive manifest does not match the receipt")
    return items


def owned(receipt, entries):
    if receipt["schema"] == 1:
        return {p for p, item in entries.items() if item.get("action") == "create"}
    return {p for p, item in entries.items() if item.get("owned") is True and item.get("sha256") is not None}


def paths(old, new):
    # Also check collisions across the two individually valid ZIPs.
    aliases = {}
    names = sorted(set(old) | set(new))
    for path in names:
        parts = path.split("/")
        for i in range(1, len(parts) + 1):
            prefix = "/".join(parts[:i])
            key = unicodedata.normalize("NFKC", prefix).casefold()
            kind = (prefix, i == len(parts))
            if aliases.setdefault(key, kind) != kind:
                raise ValueError("ambiguous rename or file/directory change")
    return names


def state(root, path):
    data = current(root, path)
    if data is None:
        return None, None
    with parent(root, path) as (fd, leaf):
        info = os.stat(leaf, dir_fd=fd, follow_symlinks=False)
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or stat.S_IMODE(info.st_mode) > 0o777:
            raise ValueError("unsupported file metadata: " + path)
        return data, stat.S_IMODE(info.st_mode)


def classify(base, local, incoming, managed):
    if base == incoming:
        return "unchanged" if local == base else "keep_local"
    if local == incoming:
        return "already_applied"
    if local != base or (base is not None and not managed):
        return "conflict"
    if base is None:
        return "create"
    return "remove" if incoming is None else "replace"


def undo_action(entry, base, local, incoming, mode, was_owned):
    # Undo only writes that this upgrade actually performed. Do not undo pre-existing matches.
    action = entry.get("action")
    if action in ("unchanged", "keep_local", "already_applied"):
        return "unchanged" if local == incoming else "keep_local"
    inverse = {"replace": "replace", "create": "remove", "remove": "create"}
    if (action not in inverse or entry.get("before_sha256") != sha(incoming)
            or (incoming is not None and not was_owned)
            or classify(incoming, incoming, base, was_owned) != action):
        raise ValueError("inconsistent undo history")
    if local != base or mode != entry.get("after_mode"):
        return "conflict"
    return inverse[action]


def compare(root, review, old, new, managed, undo_entries=None):
    remaining = LIMIT
    writes = {}
    for path in paths(old, new):
        base, incoming = old.get(path), new.get(path)
        try:
            local, mode = state(root, path)
        except (IsADirectoryError, NotADirectoryError):
            review["files"].append(dict(path=path, action="conflict", reason="path type"))
            continue
        remaining -= len(local or b"")
        if remaining < 0:
            raise ValueError("targets too large")
        restoring = undo_entries is not None
        action = (undo_action(undo_entries[path], base, local, incoming, mode, path in managed)
                  if restoring else classify(base, local, incoming, path in managed))
        changed = action in ("replace", "create", "remove")
        after = incoming if changed else local
        after_mode = mode
        if changed:
            after_mode = None if incoming is None else 0o644 if mode is None else mode
            if restoring:
                after_mode = undo_entries[path].get("before_mode")
                if incoming is not None and (type(after_mode) is not int or not 0 <= after_mode <= 0o777):
                    raise ValueError("invalid previous permissions")
            writes[path] = (local, mode, incoming, after_mode)
        owner = path in managed or (not restoring and action == "create")
        review["files"].append(dict(path=path, action=action, owned=owner and incoming is not None,
            base_sha256=sha(base), before_sha256=sha(local), sha256=sha(incoming),
            after_sha256=sha(after), before_mode=mode, after_mode=after_mode,
            local_diff=difference(path,base or b"",local or b"") if base != local else "",
            generated_diff=difference(path,base or b"",incoming or b"") if base != incoming else ""))
    return writes


def review_plan(args, root):
    previous, fingerprint = read_receipt(root, args.receipt)
    successor = child(args.receipt)
    if current(root, successor) is not None:
        raise ValueError("use the newest receipt in this chain")
    old_raw, new_raw = bounded(args.previous), bounded(args.archive)
    old, new = unpack(old_raw), unpack(new_raw)
    review = dict(schema=2, operation=args.command, root=str(args.root.resolve()),
                  device=previous["device"], inode=previous["inode"], files=[],
                  parent=args.receipt, parent_sha256=fingerprint, receipt=successor)
    if args.command == "upgrade":
        entries = manifest(previous, old_raw, old)
        ref = previous["stencil"]
        if (args.id != ref["id"] or not args.serial.strip() or args.serial == "*"
                or not re.fullmatch("[0-9a-f]{64}", args.digest)
                or (args.serial == ref["serial"] and args.digest != ref["sha256"])):
            raise ValueError("wrong stencil or inconsistent revision")
        if args.source and source_digest(args.source) != args.digest:
            raise ValueError("stencil digest mismatch")
        inputs = bounded(args.inputs)
        if not isinstance(json.loads(inputs), dict):
            raise ValueError("inputs must be a JSON object")
        review.update(stencil=dict(id=args.id, serial=args.serial, sha256=args.digest),
                      inputs_sha256=digest(inputs), source_checked=bool(args.source),
                      archive_sha256=digest(new_raw))
        writes = compare(root, review, old, new, owned(previous, entries))
    else:
        if previous.get("operation") != "upgrade" or not isinstance(previous.get("parent"), str):
            raise ValueError("undo requires an upgrade receipt")
        ancestor, check = read_receipt(root, previous["parent"])
        if (child(previous["parent"]) != args.receipt or check != previous.get("parent_sha256")
                or ancestor["stencil"]["id"] != previous["stencil"]["id"]):
            raise ValueError("invalid upgrade chain")
        entries = manifest(ancestor, old_raw, old)
        actions = manifest(previous, new_raw, new)
        if set(actions) != (set(old) | set(new)):
            raise ValueError("incomplete upgrade receipt")
        for key in ("stencil", "source_checked", "archive_sha256", "inputs_sha256"):
            review[key] = ancestor[key]
        writes = compare(root, review, new, old, owned(ancestor, entries), actions)
    review["plan_sha256"] = digest(encode(review))
    return review, writes


def restore(fd, backup, name):
    # Never overwrite an editor's concurrent creation. In that case retain the backup.
    os.link(backup, name, src_dir_fd=fd, dst_dir_fd=fd, follow_symlinks=False)
    os.unlink(backup, dir_fd=fd)


def apply(root, review, writes):
    backups = []
    with ExitStack() as handles, ExitStack() as rollback:
        logdir, name = handles.enter_context(parent(root, review["receipt"]))
        for path, (before, mode, after, new_mode) in writes.items():
            fd, leaf = handles.enter_context(parent(root, path, True))
            if state(root, path) != (before, mode):
                raise ValueError("file changed during update: " + path)
            if before is not None:
                backup = ".promarker-backup-" + uuid.uuid4().hex
                os.rename(leaf, backup, src_dir_fd=fd, dst_dir_fd=fd)
                rollback.callback(restore, fd, backup, leaf)
                if state(fd, backup) != (before, mode):
                    raise ValueError("file changed during update: " + path)
                backups.append((fd, backup, os.stat(backup, dir_fd=fd, follow_symlinks=False)))
            if after is not None:
                create(rollback, fd, leaf, after, 0o600, exact_mode=new_mode)
        for item in review["files"]:
            data, mode = state(root, item["path"])
            if (sha(data), mode) != (item["after_sha256"], item["after_mode"]):
                raise ValueError("verification failed: " + item["path"])
        if read_receipt(root, review["parent"])[1] != review["parent_sha256"]:
            raise ValueError("history changed during update")
        receipt = dict(review, verified=True, applied_at=datetime.now(timezone.utc).isoformat())
        receipt["files"] = [{k:v for k,v in row.items() if not k.endswith("_diff")} for row in review["files"]]
        create(rollback, logdir, name, encode(receipt) + b"\n", 0o600)
        rollback.pop_all()
        for fd, backup, info in backups:
            retract(fd, backup, info)
        return receipt


def run(args):
    root = os.open(args.root, DIR)
    try:
        if args.approve is not None:
            fcntl.flock(root, fcntl.LOCK_EX | fcntl.LOCK_NB)
        review, writes = review_plan(args, root)
        if any(item["action"] == "conflict" for item in review["files"]):
            return dict(review, error="conflict"), 1
        if args.approve is None:
            return review, 0
        if review["plan_sha256"] != args.approve:
            return {"error": "approval missing or stale; plan again"}, 1
        return apply(root, review, writes), 0
    finally:
        os.close(root)
