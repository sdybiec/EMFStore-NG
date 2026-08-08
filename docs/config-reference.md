# Vellum server configuration reference

Generated from `config.VellumConfigKeys.SCHEMA` (the source of truth — `ConfigSchema.toMarkdown()`). See the
production-readiness note PROD-06 for the design.

## How configuration is resolved

- **Layered sources, in precedence order** (earlier wins): environment variables → config file
  (`vellum.properties`) → built-in defaults. A key is looked up in each source until one has it.
- **Environment mapping:** a key `vellum.db.url` is read from `VELLUM_DB_URL` (uppercase; `.` and `-` → `_`).
- **Typed, fail-fast:** numeric/boolean/duration accessors reject malformed values naming the offending key;
  durations are written like `500ms`, `30s`, `5m`, `2h`, `1d`.
- **Boot validation:** `Config.validate(VellumConfigKeys.SCHEMA)` reports **every** missing/invalid key at
  once, so a misconfigured deployment surfaces its full error set on the first boot.

## Secrets are never in config files

Keys marked **Secret** are resolved through the `SecretsProvider`, not any config source — so credentials stay
out of files and images. The default binding reads injected environment: a secret `vellum.db.password` comes
from **`VELLUM_SECRET_DB_PASSWORD`** (a leading `vellum.` is dropped). A Vault/KMS binding implements the same
one-method seam. Secrets are returned as `char[]` (wipeable) and never logged.

## Keys

| Key | Required | Default | Secret | Description |
|---|---|---|---|---|
| `vellum.db.url` | yes | — | no | JDBC URL of the shared store |
| `vellum.db.user` | no | `sa` | no | Database username |
| `vellum.db.password` | yes | — | yes | Database password |
| `vellum.http.port` | no | `8443` | no | HTTPS listen port |
| `vellum.tls.keystore.path` | no | — | no | Path to the server TLS keystore (PKCS#12) |
| `vellum.tls.keystore.password` | yes | — | yes | TLS keystore password |
| `vellum.request.timeout` | no | `30s` | no | Per-request timeout (e.g. 30s, 2m) |
| `vellum.snapshot.interval` | no | `5` | no | Versions between full snapshots |
| `vellum.cache.enabled` | no | `true` | no | Wrap the store with the snapshot cache ([guide](snapshot-cache.md)) |
| `vellum.cache.budget` | no | `256MB` | no | Snapshot-cache byte budget; hot-reloadable at runtime |
| `vellum.cache.disabled-tenants` | no | — | no | Tenants whose projects bypass the cache (plaintext opt-out) |
| `vellum.cache.reuse-profiler.sample-rate` | no | `0` | no | Reuse-distance diagnostic sampling (0 = off, N = 1-in-N) |
| `vellum.keyring.master` | yes | — | yes | Master key protecting the tenant keyring |

## Secret environment variables

| Secret key | Environment variable |
|---|---|
| `vellum.db.password` | `VELLUM_SECRET_DB_PASSWORD` |
| `vellum.tls.keystore.password` | `VELLUM_SECRET_TLS_KEYSTORE_PASSWORD` |
| `vellum.keyring.master` | `VELLUM_SECRET_KEYRING_MASTER` |
