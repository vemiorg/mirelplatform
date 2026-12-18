-- Apply once before enabling MIREL_MCP_GENERATION. Existing publications stay read-only.
alter table mirel_mcp.mcp_publication add column revision_sha256 varchar(64)
    check (revision_sha256 ~ '^[0-9a-f]{64}$');
