-- Dedicated MCP schema only, after the Spring Authorization Server PostgreSQL tables.
-- Start with empty authorization rows. Re-authorize instead of importing legacy plaintext credentials.
alter table oauth2_authorization add column mcp_created_at timestamptz not null default current_timestamp;
create index mcp_grant_owner_idx on oauth2_authorization (principal_name, registered_client_id);
create index mcp_grant_code_idx on oauth2_authorization (authorization_code_value);
create index mcp_grant_token_idx on oauth2_authorization (access_token_value);
create index mcp_grant_created_idx on oauth2_authorization (mcp_created_at);
