# Editor revision storage

MIREL#3476. Legacy Web editor authorization and managed MCP draft/publication scopes remain separate.

- Local development continues to use the existing layered filesystem by default.
- Database mode (`MIREL_PROMARKER_REVISION_BACKEND=database`) uses the application PostgreSQL connection, not a second pool. Standard and bundled sample layers remain read-only fallbacks for exact versions.
- The database version is immutable. An edit or restore allocates a new serial under a per-stencil PostgreSQL row lock. Files, settings, checksum and the compatibility registry commit together. A different instance reads the committed source without a local user directory. Common settings use separate append-only revisions.
- Database mode has an explicit per-revision encoded UTF-8 JSON byte limit (`MIREL_PROMARKER_REVISION_MAX_BYTES`, default 2097152; configurable up to 16777216). The database also enforces the hard upper bound.
- No public Data API access is intended for the new tables. Existing app authorization is unchanged; the new source does not publish MCP drafts or grant access.

## Deployment and migration

Configuration and production schema migrations belong in `mirel-infra`. The SQL resource `backend/src/main/resources/promarker/editor-revisions.sql` is the application schema contract, not an automatic startup migration.

Before activation: freeze old editor writes, inventory every existing durable or local user-layer asset and registry entry, reconcile expected versions and source hashes, and back up/import any actual assets with explicit exact identities. Do not assume an empty local directory on one new instance means the old service had no user assets. Keep filesystem mode until the inventory and reviewed migration are complete. Do not activate an old filesystem writer alongside database writers. Startup checks required tables and refuses local legacy user assets rather than silently hiding them.

After activation: verify old exact revisions, built-in samples, new revision save/read/restore/generate and a fresh instance; inspect overall health. Do not roll back to filesystem mode after accepting new database saves without a reviewed source-preserving export. No production data deletion is part of this change.

## Native acceptance

`JdbcStencilRevisionAuthorityTest` targets a freshly migrated, explicitly disposable local PostgreSQL database named `mirel_durable_fixture`. Its opt-in fixture variables are `MIREL_EDITOR_TEST_DATABASE=disposable`, `MIREL_EDITOR_TEST_URL` (local/private Docker bridge JDBC URL), and `MIREL_EDITOR_TEST_PASSWORD`. Do not configure a production URL. Apply the main SQL contract followed by `backend/src/test/resources/promarker/editor-revisions-fixture.sql` to that new database. The fixture contains a synthetic registry and the real JPA entity schema with a deliberate check constraint to test rollback. The test subprocess terminates only its own disposable JVM.
