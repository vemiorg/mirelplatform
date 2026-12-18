"""Stdio-only adapter around the same client used by promarker.py."""
import json
from pathlib import Path
import sys
from typing import Any, Optional

from mcp.server.fastmcp import FastMCP
from mcp.types import CallToolResult, TextContent

if sys.flags.isolated:
    sys.path.insert(0, str(Path(__file__).resolve().parent))
from promarker import call

server = FastMCP("ProMarker")


def invoke(command, **args):
    result = call(command, args)
    return CallToolResult(
        content=[TextContent(type="text", text=json.dumps(result, ensure_ascii=False))],
        structuredContent=result, isError=not result["ok"])


@server.tool()
def search(query: str = "") -> CallToolResult:
    """Find ProMarker stencils by name, category or ID. Returns the latest serial."""
    return invoke("search", query=query)


@server.tool()
def describe(id: str, serial: str) -> CallToolResult:
    """Inspect the inputs and constraints of one pinned stencil revision."""
    return invoke("describe", id=id, serial=serial)


@server.tool()
def validate(id: str, serial: str, inputs: Optional[dict[str, Any]] = None) -> CallToolResult:
    """Check inputs and uploaded file IDs on the server without generating files."""
    return invoke("validate", id=id, serial=serial, inputs=inputs or {})


@server.tool()
def generate(id: str, serial: str, inputs: Optional[dict[str, Any]] = None) -> CallToolResult:
    """Generate a ZIP in the configured output directory. Does not apply or execute its contents."""
    return invoke("generate", id=id, serial=serial, inputs=inputs or {})


if __name__ == "__main__":
    server.run(transport="stdio")
