"""Admin-only stdio bridge. The operator selects and confirms one immutable request at launch."""
import argparse
import json
import os
from pathlib import Path
import sys

from mcp.server.fastmcp import FastMCP

sys.path.insert(0, str(Path(__file__).resolve().parent / "starter"))
import preview


def create(args):
    url = os.environ["PROMARKER_AUTHOR_URL"]
    preview.endpoint(url)
    selector = json.loads(args.selector, object_pairs_hook=preview.unique) if args.selector is not None else None
    raw, plan = preview.snapshot(args.source, args.case, args.workbook, args.mapping, selector)
    plan["endpoint"] = url
    if args.confirm != preview.digest(preview.encode(plan)):
        raise ValueError("review the preview.py plan before starting the server")
    if args.allow_submit:
        preview.check_destination(args.tenant, args.source_ref, args.serial)
    server = FastMCP("ProMarker authoring")

    @server.tool()
    def promarker_draft_plan() -> dict:
        """Inspect the operator-selected revision and endpoint without sending or exposing inputs."""
        return dict(plan, submissionEnabled=args.allow_submit,
                    tenant=args.tenant, source=args.source_ref, serial=args.serial)

    def checked():
        data = preview.post(url, raw)
        outputs = preview.verify(data, plan)
        report = preview.compare(outputs, args.expected, args.app)
        return dict(report, id=data["id"], serial=data["serial"], outputSha256=preview.output_digest(outputs),
                    requestSha256=plan["requestSha256"], stencilSha256=plan["stencilSha256"], count=len(outputs))

    @server.tool()
    def promarker_draft_preview() -> dict:
        """Run the reviewed request in the remote sandbox. Return only hashes and comparison results."""
        return checked()

    @server.tool()
    def promarker_draft_validate() -> dict:
        """Re-run the draft and compare with the required golden files and optional application."""
        report = checked()
        return dict(report, valid=not report["changes"] and not report["collisions"])

    if args.allow_submit:
        @server.tool()
        def promarker_draft_submit(request_sha256: str, output_sha256: str) -> dict:
            """Request unpublished registration of the selected draft. Never approves or publishes."""
            proposal = preview.submission(plan, args.tenant, args.source_ref, args.serial,
                                          request_sha256, output_sha256)
            report = checked()
            if (report["serial"] != args.serial or report["outputSha256"] != output_sha256
                    or report["changes"] or report["collisions"]):
                raise ValueError("draft comparison failed")
            return preview.submit(url, raw, proposal)

    return server


def arguments():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("case", type=Path)
    parser.add_argument("--expected", required=True, type=Path)
    parser.add_argument("--app", type=Path)
    parser.add_argument("--workbook", type=Path)
    parser.add_argument("--mapping")
    parser.add_argument("--selector")
    parser.add_argument("--confirm", required=True)
    parser.add_argument("--allow-submit", action="store_true")
    parser.add_argument("--tenant")
    parser.add_argument("--source-ref")
    parser.add_argument("--serial")
    return parser.parse_args()


if __name__ == "__main__":
    create(arguments()).run(transport="stdio")
