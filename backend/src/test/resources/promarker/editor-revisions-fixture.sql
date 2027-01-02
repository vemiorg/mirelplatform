-- Use only inside a fresh disposable mirel_durable_fixture database after editor-revisions.sql.
-- Minimal real Hibernate entity schema, plus one deliberately failing registry constraint.
create table mste_stencil(
  stencil_cd varchar(255) primary key,
  stencil_name varchar(255) check(stencil_name <> 'RejectFixture'),
  item_kind varchar(255),
  sort integer
);
-- Separate fixture writes used for concurrent transactions and deliberately halted child JVMs.
create table fixture_registry(id text primary key,name text not null);
