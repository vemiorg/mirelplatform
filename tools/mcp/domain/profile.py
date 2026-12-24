"""Resolve a pinned stencil and its inputs independently of the MCP transport."""
import json
import re


def _unique_keys(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("duplicate profile key")
    return result


def profile_request(root, name, command, request):
    """Read data only from an explicitly selected, repository-local profile."""
    path = root / ".promarker/project.json"
    if path.parent.is_symlink() or path.is_symlink() or not path.is_file() or path.stat().st_size > 65536:
        raise ValueError
    config = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=_unique_keys)
    if (not isinstance(config, dict) or set(config) != {"version", "profiles"}
            or type(config["version"]) is not int or config["version"] != 1 or not isinstance(config["profiles"], dict)
            or command not in ("describe", "validate", "preview", "generate")):
        raise ValueError
    profile = config["profiles"].get(name)
    if (not isinstance(profile, dict) or set(profile) - {"id", "serial", "stencilSha256", "inputs"}
            or not isinstance(profile.get("id"), str) or not profile["id"].startswith("/")
            or not isinstance(profile.get("serial"), str) or not profile["serial"].strip()
            or profile["serial"] == "*" or not isinstance(profile.get("stencilSha256"), str)
            or not re.fullmatch("[0-9a-f]{64}", profile["stencilSha256"])):
        raise ValueError
    defaults = profile.get("inputs", {})
    overrides = request.get("inputs", {})
    if (set(request) - {"inputs"} or (command == "describe" and request)
            or not isinstance(defaults, dict) or not isinstance(overrides, dict)):
        raise ValueError
    args = {"id": profile["id"], "serial": profile["serial"]}
    if command != "describe":
        args["inputs"] = {**defaults, **overrides}
    return args, profile["stencilSha256"]
