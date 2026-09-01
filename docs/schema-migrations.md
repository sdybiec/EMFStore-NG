# Database schema migrations

Vellum's shared-store schema evolves through **ordered, versioned migrations** (production-readiness PROD-02),
not ad-hoc `CREATE TABLE IF NOT EXISTS`. The migrations are the single source of truth in
`server/persistence/VellumSchema.MIGRATIONS`, run by `server/persistence/SchemaMigrator`.

## How it works

- Each change is a `Migration` with an integer `version`, a description, and idempotent SQL.
- `SchemaMigrator.migrate()` applies every migration newer than the recorded version, in order, and records
  each in a `schema_migrations` ledger. It is **idempotent** (a second run applies nothing).
- `verify()` fails fast unless the schema is exactly at the latest known version.
- A store recorded at a version **newer** than the running build is **refused** — an older node must not run
  against a schema a newer node migrated. This is what keeps a rolling fleet upgrade safe.
- Concurrent migration is safe: the DDL is idempotent and the ledger row is primary-keyed, so if two booting
  nodes race, one records the version and the other treats the duplicate as already-applied.

## Boot sequence

`ServerLauncher` runs migrations at boot on the fleet path, before any `Jdbc*` store touches a table, and
`vellum.db.migrate` selects how:

```
vellum.db.migrate = migrate    # default — apply every pending migration (idempotent, safe when nodes race)
vellum.db.migrate = verify     # refuse to boot unless the schema is exactly current (migrated out of band)
vellum.db.migrate = off        # the deployment manages the schema entirely
```

The key exists because this page previously described the boot sequence as a code sample and **nothing in the
shipped server ran it**: the `Jdbc*` stores each issued their own `CREATE TABLE IF NOT EXISTS`, `migrate()` had
no caller anywhere, and the `schema_migrations` ledger was never written. Those per-store statements are still
there and still idempotent; what changed is that the ledger now records the schema version, so the
newer-than-this-build refusal above can actually fire.

## Zero-downtime additive changes

During a rolling upgrade both old and new nodes run against the same store, so migrations must be
**backward-compatible**: only *additive*, nullable changes between adjacent releases.

- **Add a nullable column** (or a new table, or an index) — old nodes ignore it; new nodes populate it. `V2`
  is the worked example: `ALTER TABLE versions ADD COLUMN IF NOT EXISTS seq BIGINT`, the column the
  history/audit projection (PROD-09) will tail by. Nothing writes it yet, so adding it is a no-op for running
  nodes.
- **Never** drop or rename a column/table, or narrow a type, in the same release that still-running old nodes
  depend on. A destructive change is a **two-release** dance: release N adds the new shape and dual-writes;
  release N+1 (once no old nodes remain) removes the old shape in a later migration.
- Backfills of a new column run as a separate, resumable job (see PROD-11 admin job orchestration), not inside
  the migration transaction.

## Adding a migration

Append to `VellumSchema.MIGRATIONS` with the next version number and idempotent SQL; add a golden expectation
to `SchemaMigratorTest` if it changes the table set. Do not edit or reorder a shipped migration — history is
append-only, exactly like the version store it manages.
