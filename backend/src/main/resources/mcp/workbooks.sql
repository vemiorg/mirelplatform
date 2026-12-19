-- Optional. The runtime role needs SELECT only. Grant only the intended selector and projection.
-- selector_json is compact JSON with sorted keys, e.g. '{"tableId":"product"}'.
create table mirel_mcp.mcp_workbook (
    tenant_id varchar(36) not null, subject_id varchar(36) not null, client_id varchar(100) not null,
    stencil_id varchar(256) not null, serial varchar(32) not null,
    settings_sha256 varchar(64) not null check (settings_sha256 ~ '^[0-9a-f]{64}$'),
    mapping_id varchar(128) not null, source_id varchar(128) not null, revision varchar(128) not null,
    selector_json varchar(512) not null, expires_at timestamptz not null,
    content_sha256 varchar(64) not null check (content_sha256 ~ '^[0-9a-f]{64}$'),
    content bytea not null check (octet_length(content) between 1 and 8388608),
    primary key (tenant_id, subject_id, client_id, stencil_id, serial, mapping_id, source_id, revision, selector_json),
    foreign key (tenant_id, subject_id, client_id, stencil_id, serial)
        references mirel_mcp.mcp_publication on delete cascade
);
