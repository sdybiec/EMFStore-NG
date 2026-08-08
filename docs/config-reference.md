# Vellum server configuration reference

Generated from `config.VellumConfigKeys.SCHEMA` (the source of truth — `ConfigSchema.toMarkdown()`). See the
production-readiness note PROD-06 for the design.

The runnable server (`launch.ServerLauncher`) reads its configuration through this schema —
`ServerLauncher.Config.from(config.Config)` maps each `vellum.*` key below to the launch config, so ports,
worker threads, connection-pool size, quotas, and TLS are all typed, documented keys rather than ad-hoc
environment reads.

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
| `vellum.db.url` | yes | — | no | JDBC URL of the shared store (omit for a standalone in-memory node) |
| `vellum.db.user` | no | `sa` | no | Database username |
| `vellum.db.password` | yes | — | yes | Database password |
| `vellum.db.pool.size` | no | `10` | no | Max pooled connections on the fleet path (0 = unpooled) |
| `vellum.repository.port` | no | `8080` | no | Client-facing repository HTTP(S) port (0 = ephemeral) |
| `vellum.admin.port` | no | `8081` | no | Operator admin HTTP(S) port (0 = ephemeral) |
| `vellum.worker.threads` | no | `16` | no | Repository-port request worker threads |
| `vellum.request.timeout` | no | `30s` | no | Server-side per-request receive/response deadline (e.g. 30s, 2m) |
| `vellum.repository.tls.keystore` | no | — | no | Repository-port TLS keystore (PKCS#12); omit for plaintext |
| `vellum.repository.tls.password` | no | — | yes | Repository-port TLS keystore password |
| `vellum.admin.tls.keystore` | no | — | no | Admin-port TLS keystore (PKCS#12); omit for plaintext |
| `vellum.admin.tls.password` | no | — | yes | Admin-port TLS keystore password |
| `vellum.users` | no | `admin:admin` | no | Development auth: user:password[,user:password] (bind an IdP in production) |
| `vellum.operators` | no | — | no | Usernames granted the operator role (default: the first user) |
| `vellum.identity.max-commits` | no | — | no | Per-identity commit budget (omit for uncapped) |
| `vellum.identity.max-operations` | no | — | no | Per-identity operation budget (omit for uncapped) |
| `vellum.snapshot.interval` | no | `5` | no | Versions between full snapshots |
| `vellum.cache.enabled` | no | `true` | no | Wrap the store with the snapshot cache (docs/snapshot-cache.md) |
| `vellum.cache.budget` | no | `256MB` | no | Snapshot-cache byte budget; hot-reloadable at runtime |
| `vellum.cache.disabled-tenants` | no | — | no | Tenants whose projects bypass the cache (plaintext opt-out) |
| `vellum.cache.reuse-profiler.sample-rate` | no | `0` | no | Reuse-distance diagnostic sampling (0 = off, N = 1-in-N) |
| `vellum.keyring.master` | yes | — | yes | Master key protecting the tenant keyring |

## Secret environment variables

| Secret key | Environment variable |
|---|---|
| `vellum.db.password` | `VELLUM_SECRET_DB_PASSWORD` |
| `vellum.repository.tls.password` | `VELLUM_SECRET_REPOSITORY_TLS_PASSWORD` |
| `vellum.admin.tls.password` | `VELLUM_SECRET_ADMIN_TLS_PASSWORD` |
| `vellum.keyring.master` | `VELLUM_SECRET_KEYRING_MASTER` |

The two TLS keystore passwords are **optional** secrets — needed only when that port serves HTTPS. Each may
also be supplied as a plain config value (`VELLUM_REPOSITORY_TLS_PASSWORD` / `VELLUM_ADMIN_TLS_PASSWORD`) for
development; the `SecretsProvider` form above is preferred in production.
