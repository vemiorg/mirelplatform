-- Fresh installation only. Run in one transaction with postgresql.sql.
create schema mirel_mcp;
set local search_path to mirel_mcp;

-- Spring Authorization Server 1.5 JDBC columns for PostgreSQL.
create table oauth2_registered_client (
    id varchar(100) primary key, client_id varchar(100) not null unique,
    client_id_issued_at timestamptz not null default current_timestamp,
    client_secret text, client_secret_expires_at timestamptz, client_name text not null,
    client_authentication_methods text not null, authorization_grant_types text not null,
    redirect_uris text, post_logout_redirect_uris text, scopes text not null,
    client_settings text not null, token_settings text not null
);
create table oauth2_authorization_consent (
    registered_client_id varchar(100) not null, principal_name varchar(200) not null,
    authorities text not null, primary key (registered_client_id, principal_name)
);
create table oauth2_authorization (
    id varchar(100) primary key, registered_client_id varchar(100) not null,
    principal_name varchar(200) not null, authorization_grant_type text not null,
    authorized_scopes text, attributes text, state text,
    authorization_code_value text, authorization_code_issued_at timestamptz,
    authorization_code_expires_at timestamptz, authorization_code_metadata text,
    access_token_value text, access_token_issued_at timestamptz, access_token_expires_at timestamptz,
    access_token_metadata text, access_token_type text, access_token_scopes text,
    oidc_id_token_value text, oidc_id_token_issued_at timestamptz, oidc_id_token_expires_at timestamptz,
    oidc_id_token_metadata text, refresh_token_value text, refresh_token_issued_at timestamptz,
    refresh_token_expires_at timestamptz, refresh_token_metadata text,
    user_code_value text, user_code_issued_at timestamptz, user_code_expires_at timestamptz,
    user_code_metadata text, device_code_value text, device_code_issued_at timestamptz,
    device_code_expires_at timestamptz, device_code_metadata text
);
create table mcp_publication (
    tenant_id varchar(36) not null, subject_id varchar(36) not null,
    client_id varchar(100) not null references oauth2_registered_client(client_id),
    stencil_id varchar(256) not null, serial varchar(32) not null, stencil_name varchar(256) not null,
    settings_sha256 varchar(64) not null check (settings_sha256 ~ '^[0-9a-f]{64}$'),
    primary key (tenant_id, subject_id, client_id, stencil_id, serial)
);
