# ADR 0003 — Local username/password credential store (`local` auth provider)

- **Status:** Accepted — implemented (Phases 1–3)
- **Date:** 2026-08-09
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0001](0001-repository-module-split.md) (the `security` core/server split and the pluggable
  `AuthenticationStrategy`/store seams this decision extends),
  [authentication-and-access-control.md](../authentication-and-access-control.md) (the provider model —
  `memory`/`ldap`/`oidc` — and the `SessionStore`/`AclStore` JDBC pattern this mirrors)

---

## Context

Vellum selects an authentication provider from `vellum.auth.provider`: `memory` (the development default),
`ldap` (bind against a directory), or `oidc` (verify an IdP-issued JWT). All three either delegate identity to an
external system (`ldap`, `oidc`) or hold credentials only in process config. There is today **no way for Vellum
to be its own identity provider** — to persist its own users and passwords and manage their lifecycle — which an
airgapped, self-contained, or "no external IdP available" deployment needs.

The `memory` provider is the degenerate shape of exactly this: `InMemoryAuthenticationStrategy` keeps a
`Map<username, password>` seeded from `vellum.users` and authenticates with `Objects.equals(expected, presented)`.
It is **plaintext, non-constant-time, in-config, and lifecycle-less** — fine as a dev stub, unacceptable as a
real credential store.

Four facts frame the decision:

1. **The store pattern already exists to copy.** `SessionStore` (`save`/`find`/`delete`) and `AclStore` are
   neutral core interfaces with in-memory defaults and JDBC impls in `security.server`. `JdbcSessionStore` is the
   template: constructor takes a `DataSource`, runs `CREATE TABLE IF NOT EXISTS …` on construction, uses only
   `java.sql`, and is **fleet-shared** — every node sees the same rows. A credential store is the same shape.

2. **There is no password KDF anywhere.** The `crypto/` package is rich (AES-GCM, ChaCha20-Poly1305, HSM,
   tenant keyrings, escrow, PQ) but has **nothing for password hashing** — no PBKDF2/bcrypt/scrypt/Argon2. The JDK
   ships PBKDF2 (`SecretKeyFactory("PBKDF2WithHmacSHA256")`) with no dependency; the memory-hard alternatives
   (Argon2id/scrypt) need a third-party library, which the JDK-only core avoids.

3. **The supporting seams are present.** `SecretsProvider.find(name) → Optional<char[]>` (the `VELLUM_SECRET_*`
   source) can supply a pepper; a core `RateLimiter` exists for login backoff; `AdminHttpServer` is the audited
   operator tier where user management would attach; `SessionManager` already issues/revokes sessions.

4. **Two things the other providers never needed are net-new.** `ldap`/`oidc` hold **no** secret and manage
   **no** users. A local store introduces (a) a persistent, sensitive **password-verifier** at rest, and (b) a
   **user-lifecycle surface** (create / reset / disable / lock). Both are the real work; the strategy itself is
   the easy part.

## Decision

Add **`vellum.auth.provider=local`** — Vellum as its own username/password identity provider — as a fifth
`AuthenticationStrategy` behind the existing seam, backed by two new core seams (a **credential store** and a
**password hasher**) with JDBC/JDK-only production impls, phased so that login lands first and the admin surface
and account-protection follow.

### 1. Password verifier: hash, never store recoverable

Authentication verifies against a stored **verifier**, never a recoverable password.

- **Pluggable KDF behind a `PasswordHasher` seam.** The default is **PBKDF2-HMAC-SHA256** (JDK-native, ~600k
  iterations per current OWASP guidance) so the core stays dependency-free; **Argon2id**/scrypt drop in behind the
  same seam for deployments that accept a vetted library.
- **Self-describing verifier string (algorithm agility).** Store `algorithm + params + per-user-salt + hash` as a
  PHC/modular-crypt string (e.g. `$pbkdf2-sha256$i=600000$<salt>$<hash>`). A correct login whose stored params are
  below the current target triggers a transparent **rehash-on-login** upgrade — raising the work factor or
  switching KDF needs no mass reset.
- **Pepper from `SecretsProvider`.** An optional server-wide secret (`VELLUM_SECRET_*`), HMAC'd into the password
  before the KDF and kept **out of the database**, so a stolen DB alone is not crackable. The verifier records the
  algorithm, iterations, and salt but **not** the pepper, so pepper rotation is a reset migration rather than a hot
  swap — see the custody & rotation guidance below.
- **Constant-time compare + dummy-hash for unknown users**, so "no such user" and "wrong password" are
  indistinguishable in result and timing — closing the enumeration and timing gaps the `memory` provider leaves
  open.
- **`char[]` on the verify path.** `Credentials.password()` is a `String` (immutable, un-zeroable). Carry the
  password as `char[]` through hashing where practical so it can be cleared.

### 2. Credential store seam, JDBC-backed and fleet-shared

Introduce a neutral **`CredentialStore`** core interface mirroring `SessionStore` — lookup a user's verifier and
status, upsert, disable/delete — with an in-memory default (still hashed; **no plaintext**) and a
**`JdbcCredentialStore` in `security.server`** built exactly like `JdbcSessionStore` (`DataSource`,
`CREATE TABLE IF NOT EXISTS users(...)`, `java.sql` only). JDBC-backing makes users **fleet-consistent** — every
node authenticates against the same store, as sessions and ACLs already are. Columns: `username` (PK),
`verifier`, `status` (enabled/locked/expired), `failed_attempts` + `locked_until`, `must_change_password`,
`password_changed_at`, created/updated (and optional password history).

### 3. Enforcement, phased

- **Phase 1 — authenticate.** `LocalPasswordAuthenticationStrategy` (verify `Credentials` against the
  `CredentialStore` via the `PasswordHasher`), the two seams and their JDBC/in-memory impls, `vellum.auth.*`
  config keys **boot-validated** like `ldap`/`oidc`, and an **idempotent first-admin bootstrap** (seed one admin
  from config/secret once, then managed in the store — never a default `admin:admin`). Login works, fleet-shared.
- **Phase 2 — user lifecycle.** An audited **operator-tier** surface (`AdminHttpServer`, not the repository port):
  create, set/reset password, enable/disable, lock/unlock, delete, force-change-on-next-login; **self-service
  change-password** (verify old → set new); and **session revocation on password change/reset** via the shared
  `SessionStore`.
- **Phase 3 — account protection & policy.** Failed-login **backoff/lockout** (store counters or the core
  `RateLimiter`, keyed per-username *and* per-source) and an optional **`PasswordPolicy`** seam (length floor +
  offline breached-password screening, per NIST 800-63B — not forced complexity/rotation).

> **Implementation status.** Phase 1 landed the `PasswordHasher`/`CredentialStore` seams, `Pbkdf2PasswordHasher`,
> `JdbcCredentialStore`, `LocalPasswordAuthenticationStrategy`, config + boot validation, and bootstrap-admin.
> Phase 2 landed the operator user-lifecycle surface (`LocalUserAdmin` behind `AdminControlApi`'s operator gate +
> audit, exposed on `AdminHttpServer` `/admin/users*` and `AdminHttpClient`): create / reset / enable-disable /
> delete / list, self-service change-password, and **session revocation** on any credential change
> (`SessionStore.deleteByUser` → `SessionManager.revokeUser`, fleet-wide). Phase 3 landed opt-in account protection
> — a `LoginThrottle` seam with an `InMemoryLoginThrottle` (exponential backoff, wired into the strategy) and a
> `PasswordPolicy` seam with `BasicPasswordPolicy` (length floor + deny list, enforced in `LocalUserAdmin`), both
> off by default and configured via `vellum.auth.local.*`. Lockout is fleet-shared over the datasource
> (`JdbcLoginThrottle`) so backoff can't be reset by rotating nodes, and per-node (`InMemoryLoginThrottle`) for a
> standalone node; both compute identical windows through the shared `LoginBackoff` helper.

### 4. Selection, coexistence, and the fate of `memory`

`local` is a peer value of `vellum.auth.provider`, wired at the composition root exactly as the other providers
are. It **supersedes `memory` for anything real**; `memory` stays the zero-dependency dev default, and its
plaintext `Objects.equals` compare is either fixed or explicitly labelled dev-only so it is not mistaken for this.
Alongside an external IdP, `local` is the natural **break-glass / service-account** store (a composite strategy:
try `oidc`, fall back to `local` for a small admin set); as the sole provider it serves airgapped/self-contained
deployments. Migration promotes `vellum.users` entries into the store with a forced first reset.

## Options considered

- **A — Do nothing; use `memory` or an external IdP.** `memory` is plaintext/lifecycle-less; `ldap`/`oidc` require
  infrastructure a self-contained deployment may not have. **Rejected** — it leaves the "Vellum as its own IdP"
  gap this ADR exists to close. (`memory` is kept as the dev default, not the answer here.)
- **B — Local store, PBKDF2 default behind a `PasswordHasher` seam.** **Chosen** (§1): no new core dependency,
  and Argon2id/scrypt remain a drop-in when a library is acceptable.
- **C — Local store, Argon2id required.** Stronger memory-hard default, but forces a third-party crypto dependency
  into a JDK-only core. **Rejected as the default**, retained as a seam implementation.
- **D — Reversible/encrypted password storage (encrypt-don't-hash).** **Rejected** — reversible storage of
  credentials is a security anti-pattern; authentication needs a one-way verifier.
- **E — Reuse `InMemoryAuthenticationStrategy`'s `Objects.equals` compare.** **Rejected** — plaintext,
  non-constant-time, enumerable; unfit for a real store (§1).
- **Storage: config-only (extend `vellum.users`).** **Rejected** — not persistent, not fleet-shared, no lifecycle;
  a JDBC store mirroring `SessionStore`/`AclStore` is the established pattern (§2).
- **Account protection: permanent hard lockout.** **Rejected as the default** — enables lockout-DoS against a
  victim; prefer exponential backoff/throttling with admin/self unlock (§3, Phase 3).

## Consequences

**Positive**
- Vellum can authenticate its own users with no external IdP — the airgapped/self-contained story — using the
  same `AuthenticationStrategy` seam, so the server is unaware which provider is wired in.
- Credentials are fleet-consistent (JDBC store) and safely stored (per-user-salted KDF + optional pepper +
  algorithm agility with rehash-on-login).
- The default path stays dependency-free (PBKDF2), with a clean upgrade to Argon2id behind the `PasswordHasher`
  seam.

**Negative / costs**
- **A new sensitive-data surface at rest.** The DB now holds password verifiers; backups and replicas carry them.
  Hashing + pepper is the mitigation (optionally column-encryption via the existing keyring), but this is a real
  posture change the `ldap`/`oidc` providers never introduce.
- **A net-new admin surface** (Phase 2): user provisioning, password reset, and session revocation are code and
  audit surface the other providers don't have, plus the bootstrap-first-admin problem to get right.
- **Anti-abuse is now Vellum's job** (Phase 3): lockout/backoff, enumeration/timing defenses — concerns an
  external IdP would otherwise own.

**Neutral / watch-items**
- The password still crosses the wire on login (in `Credentials`), so **TLS is required** — unchanged from
  `memory`/`ldap`, but load-bearing here.
- KDF work factor is a latency/throughput trade-off on the login path; it must be tunable (and rehash-on-login
  makes raising it non-disruptive).
- `Credentials.password()` being a `String` limits zeroing; a `char[]` verify path is preferred but is a small
  API ripple to weigh.
- **Pepper rotation is disruptive by construction.** The verifier does not record which pepper produced it, so
  changing (or adding/removing) the pepper invalidates every existing verifier, and there is no online re-pepper
  (the server never holds the plaintext). Rotation therefore means a forced credential reset for all `local` users,
  planned as a maintenance event — unlike the versioned tenant keyring (`VersionedPayloadCipher`), which rotates
  data-at-rest keys gracefully. Custody and the reset procedure are documented in
  [authentication-and-access-control.md](../authentication-and-access-control.md#pepper-custody--rotation-the-local-provider).

## References

- Authentication & access control (provider model; `SessionStore`/`AclStore` JDBC pattern; TLS posture):
  [`docs/authentication-and-access-control.md`](../authentication-and-access-control.md)
- ADR 0001 — the `security` core/server split and composition-root injection this extends:
  [`0001-repository-module-split.md`](0001-repository-module-split.md)
- Current state: `repository-core` `InMemoryAuthenticationStrategy` (plaintext `Objects.equals` compare, seeded
  from `vellum.users`); `repository-server` `JdbcSessionStore` (the `DataSource` + `CREATE TABLE IF NOT EXISTS`
  fleet-shared store to mirror); `repository-core` `config.SecretsProvider` (pepper source),
  `protocol.RateLimiter` (login backoff), `security.SessionManager` (session revocation)
