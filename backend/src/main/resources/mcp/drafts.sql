-- Run once as the MCP schema owner. Grant SELECT and INSERT only to the runtime role.
-- The immutable row is also the successful submission record. No inputs, workbook or rendered text.
create table mirel_mcp.promarker_draft (
    tenant_id varchar(36) not null,
    stencil_id varchar(256) not null,
    serial varchar(7) not null check (serial ~ '^[0-9]{6}[A-Z]$'),
    revision_sha256 varchar(64) not null check (revision_sha256 ~ '^[0-9a-f]{64}$'),
    settings_sha256 varchar(64) not null check (settings_sha256 ~ '^[0-9a-f]{64}$'),
    request_sha256 varchar(64) not null check (request_sha256 ~ '^[0-9a-f]{64}$'),
    output_sha256 varchar(64) not null check (output_sha256 ~ '^[0-9a-f]{64}$'),
    source_ref varchar(256) not null,
    submitted_by varchar(36) not null,
    submitted_at timestamptz not null default current_timestamp,
    source_files bytea not null check (octet_length(source_files) between 1 and 2097152),
    primary key (tenant_id, stencil_id, serial)
);
