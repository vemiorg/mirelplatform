-- Durable legacy Web editor user layer. Apply through mirel-infra before explicitly enabling database mode.
-- New tables only. No legacy data import/delete or change to MCP publication/draft authority.
create table mste_editor_revision_lock (
  lock_key text primary key
);
create table mste_editor_revision (
  stencil_id text not null,
  serial text not null check (serial ~ '^[0-9]{6}[A-Z]+$'),
  settings text not null,
  source_files bytea not null check (octet_length(source_files) between 1 and 16777216),
  source_sha256 text not null check (source_sha256 ~ '^[0-9a-f]{64}$'),
  created_at timestamptz not null default now(),
  primary key (stencil_id, serial)
);
create table mste_editor_common_revision (
  category_id text not null,
  revision bigint not null check (revision > 0),
  body text not null check (octet_length(body) <= 16777216),
  created_at timestamptz not null default now(),
  primary key (category_id, revision)
);
alter table mste_editor_revision_lock enable row level security;
alter table mste_editor_revision enable row level security;
alter table mste_editor_common_revision enable row level security;
revoke all on mste_editor_revision_lock,mste_editor_revision,mste_editor_common_revision from public;
do $$ begin
  if exists(select 1 from pg_roles where rolname='anon') then
    execute 'revoke all on mste_editor_revision_lock,mste_editor_revision,mste_editor_common_revision from anon';
  end if;
  if exists(select 1 from pg_roles where rolname='authenticated') then
    execute 'revoke all on mste_editor_revision_lock,mste_editor_revision,mste_editor_common_revision from authenticated';
  end if;
  -- The application JDBC owner is the only intended consumer; no Data API access.
  if exists(select 1 from pg_roles where rolname='service_role') then
    execute 'revoke all on mste_editor_revision_lock,mste_editor_revision,mste_editor_common_revision from service_role';
  end if;
end $$;
-- Revision records are append-only. Lock rows may be read and acquired, not changed.
create function mste_reject_editor_revision_mutation() returns trigger language plpgsql as $$
begin raise exception 'Editor revision is immutable'; end $$;
create trigger mste_editor_revision_immutable before update or delete on mste_editor_revision
  for each row execute function mste_reject_editor_revision_mutation();
create trigger mste_editor_common_revision_immutable before update or delete on mste_editor_common_revision
  for each row execute function mste_reject_editor_revision_mutation();
