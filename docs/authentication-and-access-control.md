# Authentication & Access Control

How a Vellum node decides **who you are** and **what you may do** — the model, its configuration, its
extension points, and its trust posture. Written for two audiences:

- **Operations** — the [Configuration](#configuration) and [Deployment recipes](#deployment-recipes) sections:
  how to set up users, roles, an external identity provider, shared stores, TLS, and secrets.
- **Security** — the [Model](#the-model), [Request lifecycle](#request-lifecycle),
  [Extending](#extending-authentication-and-authorization), and [Trust boundaries & posture](#trust-boundaries--posture)
  sections: how access decisions are made, what is guaranteed, and what is not.

Every claim here is exercised by a test named in [Where this is verified](#where-this-is-verified), so the
document tracks the code rather than drifting from it. Specification reference: **§10 (security)**, §13.2
(permission administration), §14.7 (fleet / horizontal scale).

---

## The model

Access control is two independent, pluggable layers behind small SPIs in `repository-core`
(`…repository.security`), with the infrastructure-backed implementations in `repository-server`
(`…repository.security.server`):

| Layer | SPI | Question it answers | Default | Production option |
|---|---|---|---|---|
| **Authentication** | `AuthenticationStrategy` | Are these credentials valid, and for whom? | `InMemoryAuthenticationStrategy` (a `username → password` map) | `LdapAuthenticationStrategy` (LDAP bind), `JwtBearerAuthenticationStrategy` (OIDC/JWT), or `LocalPasswordAuthenticationStrategy` (hashed local store) |
| **Sessions** | `SessionStore` (via `SessionManager`) | Is this an unexpired, known session? | `InMemorySessionStore` (single node) | `JdbcSessionStore` (shared across a fleet) |
| **Authorization** | `AuthorizationStrategy` / `AclStore` | May this user take this action on this project? | `AclAuthorizationStrategy` + `InMemoryAclStore` | `JdbcAclStore` (shared ACL across a fleet) |

Authentication produces a **session**; every subsequent call presents the session and is **authorized** per
action. The two layers never mix: a valid session says nothing about permissions, and a permission grant is
meaningless without a session behind it.

### The authorization vocabulary — Role × Action

Authorization is a **per-project ACL**. Each user holds at most one **role** on each project, and roles are
**ranked and cumulative** (`ADMIN ⊇ WRITER ⊇ READER`). Each guarded service call names an **action**, and an
action carries the *minimum* role it requires. Access is granted iff `userRole.satisfies(action.requiredRole)`.

| Action | Min role | Guards (examples) |
|---|---|---|
| `READ` | `READER` | checkout, history, diff, snapshot stream |
| `WRITE` | `WRITER` | commit, update, sync, lock |
| `ADMINISTER` | `ADMIN` | share, delete, manage permissions |

Two grant mechanics matter:

- **Sharing a project makes the sharer its `ADMIN` owner** — `SecuredRepositoryService.share(...)` calls
  `grantOwner`, so the first person to publish a project can immediately administer it (spec §6.1).
- **Permission administration** (`grant` / `revoke` a role) is itself an `ADMINISTER`-level operation
  (spec §13.2).

### A second, separate tier: the server-operator role

The **operator control surface** (`AdminControlApi` — drain, reconcile, restore, tenant lifecycle, live config)
is *not* governed by per-project ACLs. It is gated by a flat **server-operator** role: the set of usernames in
`vellum.operators`. Every admin call resolves the session, checks it holds the operator role, and writes an
**audit** record. Keep this tier small; it is the keys-to-the-node tier, distinct from any project role.

---

## Request lifecycle

The enforcement point is `SecuredRepositoryService`, which wraps the plain `RepositoryService` and guards every
method as `(session, projectId, action)`. Over HTTP, a client logs in once and then carries its session token in
the **`X-Session-Id`** request header on every call.

```mermaid
sequenceDiagram
    participant C as Client
    participant S as SecuredRepositoryService
    participant Auth as SessionManager / AuthenticationStrategy
    participant Az as AuthorizationStrategy (ACL)

    C->>S: login(username, password)
    S->>Auth: authenticate(credentials)
    alt bad credentials
        Auth-->>C: AuthenticationException  (HTTP 401)
    else valid
        Auth-->>S: session (SessionId, username, TTL)
        S-->>C: SessionId
    end

    C->>S: checkout(projectId)  [X-Session-Id: …]
    S->>Auth: resolve(SessionId)
    alt missing / expired
        Auth-->>C: AuthenticationException  (HTTP 401)
    else live
        S->>Az: authorize(session, projectId, READ)
        alt role insufficient / none
            Az-->>C: AccessDeniedException  (HTTP 403)
        else permitted
            Az-->>S: ok
            S-->>C: CheckoutResult
        end
    end
```

- **Sessions** default to a **30-minute TTL**; `SessionManager.refresh` extends the lease, `resolve` rejects a
  missing or expired one. Time is injected, so expiry is deterministically testable.
- **Failures map to their wire status and back to their type**: `AuthenticationException → 401`,
  `AccessDeniedException → 403`. A refused call changes no state — the guard runs before the repository is
  touched.
- **The Hessian RPC port carries no per-call session** (see [Trust boundaries](#trust-boundaries--posture)).

---

## Configuration

The built-in node bootstrap is `ServerLauncher`, configured through the validated `vellum.*` keys (see
[config-reference.md](config-reference.md)) or their `VELLUM_*` environment equivalents. The auth-relevant keys:

| Key / env var | Default | Meaning |
|---|---|---|
| `vellum.auth.provider` / `VELLUM_AUTH_PROVIDER` | `memory` | Selects the authentication provider: `memory` (the `vellum.users` map), `ldap` (bind against a directory), `oidc` (verify JWT bearer tokens), or `local` (Vellum's own hashed store). |
| `vellum.auth.ldap.url` / `VELLUM_AUTH_LDAP_URL` | — | LDAP(S) provider URL — **required** when `vellum.auth.provider=ldap` (e.g. `ldaps://ldap.corp:636`). |
| `vellum.auth.ldap.dn-pattern` / `VELLUM_AUTH_LDAP_DN_PATTERN` | — | Bind-DN pattern with `{0}` for the username — **required** for `ldap` (e.g. `uid={0},ou=people,dc=corp`). |
| `vellum.auth.oidc.issuer` / `VELLUM_AUTH_OIDC_ISSUER` | — | Expected token `iss` — **required** for `oidc` (e.g. `https://idp.corp/realms/vellum`). |
| `vellum.auth.oidc.audience` / `VELLUM_AUTH_OIDC_AUDIENCE` | — | Expected token `aud` — **required** for `oidc`. |
| `vellum.auth.oidc.jwks-uri` / `VELLUM_AUTH_OIDC_JWKS_URI` | — | JWKS URI whose RSA/EC/Ed25519 keys verify token signatures — **required** for `oidc`. |
| `vellum.auth.oidc.username-claim` / `VELLUM_AUTH_OIDC_USERNAME_CLAIM` | `preferred_username` | Token claim taken as the principal (falls back to `sub`). |
| `vellum.auth.local.pbkdf2-iterations` / `VELLUM_AUTH_LOCAL_PBKDF2_ITERATIONS` | `600000` | PBKDF2 work factor for the `local` provider (boot-validated against a safe floor). |
| `vellum.auth.local.pepper` / `VELLUM_AUTH_LOCAL_PEPPER` | — | Optional server-wide pepper HMAC'd into `local` hashes — prefer `VELLUM_SECRET_*`; kept out of the datastore. Rotating it (or adding/removing it) invalidates every existing `local` verifier — see [Pepper: custody & rotation](#pepper-custody--rotation-the-local-provider). |
| `vellum.auth.local.bootstrap-username` / `VELLUM_AUTH_LOCAL_BOOTSTRAP_USERNAME` | — | With a bootstrap password, seeds this admin into the `local` store once when absent. |
| `vellum.auth.local.bootstrap-password` / `VELLUM_AUTH_LOCAL_BOOTSTRAP_PASSWORD` | — | Bootstrap admin password — prefer `VELLUM_SECRET_*`; used only to seed a missing bootstrap user. |
| `vellum.auth.local.max-login-failures` / `VELLUM_AUTH_LOCAL_MAX_LOGIN_FAILURES` | `0` | Failed logins before lockout with exponential backoff; `0` disables it. |
| `vellum.auth.local.lockout-seconds` / `VELLUM_AUTH_LOCAL_LOCKOUT_SECONDS` | `60` | Base lockout window; doubles per further failure up to a cap. |
| `vellum.auth.local.min-password-length` / `VELLUM_AUTH_LOCAL_MIN_PASSWORD_LENGTH` | `0` | Minimum length required of new passwords; `0` disables the check. |
| `vellum.auth.local.password-denylist` / `VELLUM_AUTH_LOCAL_PASSWORD_DENYLIST` | — | Comma-separated passwords to reject (breached/common), case-insensitive. |
| `vellum.users` / `VELLUM_USERS` | `admin:admin` | `memory`-provider credentials: `user:pass,user:pass,…` — seeds the in-memory `AuthenticationStrategy`. |
| `vellum.operators` / `VELLUM_OPERATORS` | first user | Usernames granted the **server-operator** role (comma-separated). |
| `vellum.db.url` / `VELLUM_DB_URL` | — | A JDBC URL switches the node to **fleet mode**: sessions **and** ACLs move to the shared database (`JdbcSessionStore`, `JdbcAclStore`), so a login or grant on one node is honored on every node. |
| `vellum.db.user`, `vellum.db.password` | — | JDBC credentials; prefer the secret indirection below for the password. |
| `VELLUM_SECRET_DB_PASSWORD` | — | Resolved via the `SecretsProvider` seam so the DB password stays out of plain config; falls back to `vellum.db.password` only if unset. |
| `vellum.repository.tls.keystore` / `…password` | plaintext | PKCS#12 keystore turning the **client-facing** port to HTTPS. |
| `vellum.admin.tls.keystore` / `…password` | plaintext | Independent keystore for the **operator admin** port (often an internal CA). |
| `vellum.hessian.tls.keystore` / `…password` | plaintext | Independent keystore for the optional Hessian port. |

**Standalone vs. fleet is automatic:** no JDBC URL ⇒ single, in-memory node (dev/demo); a JDBC URL ⇒ every
identity-bearing store (sessions, ACLs, quotas) lives in the shared DB, and many launched nodes behind a load
balancer share one consistent authz state.

### External identity providers — config-selectable (LDAP, OIDC, local)

`ServerLauncher` selects the authentication provider from **`vellum.auth.provider`**, all through configuration —
**no composition-root Java**:

- **`memory`** (default) — username→password from `vellum.users`, **plaintext and in-config**; a dev stub, not for
  real use.
- **`ldap`** — binds each login against a directory with `LdapAuthenticationStrategy` over `JndiDirectoryBinder`;
  needs `vellum.auth.ldap.url` and `vellum.auth.ldap.dn-pattern` (see [recipe 4](#4-ldap-authentication-config-only)).
- **`oidc`** — verifies an IdP-issued **JWT bearer token offline** with `JwtBearerAuthenticationStrategy`: the
  client presents the token, and Vellum checks its RSA (`RS256/384/512`), ECDSA (`ES256/384/512`), or EdDSA
  (`Ed25519`) signature against the IdP's JWKS (`vellum.auth.oidc.jwks-uri`, fetched and cached), then the
  `iss`/`aud`/`exp` claims, and takes the principal from `vellum.auth.oidc.username-claim` (default
  `preferred_username`, falling back to `sub`). Vellum never sees the user's password — the IdP already
  authenticated them (see [recipe 5](#5-oidc--jwt-bearer-tokens-config-only)).
- **`local`** — **Vellum as its own username/password IdP** (ADR 0003), for airgapped / self-contained
  deployments. `LocalPasswordAuthenticationStrategy` verifies against a `CredentialStore` (in-memory for a single
  node, `JdbcCredentialStore` fleet-shared over the datasource — like sessions and ACLs) using a `PasswordHasher`.
  Passwords are stored **only as salted PBKDF2 verifiers** (self-describing PHC strings, so raising the work factor
  **rehashes on next login**), with an optional server-wide **pepper** (`VELLUM_SECRET_*`, kept out of the DB) and
  constant-time / dummy-hash timing defenses. A one-time **bootstrap admin** is seeded from
  `vellum.auth.local.bootstrap-username` + `-password` when absent (see [recipe 6](#6-local-usernamepassword-store-config-only)).
  **User lifecycle** is managed on the operator tier (`AdminControlApi` / `AdminHttpServer`, audited): create,
  reset password, enable/disable, delete, list — plus **self-service change-password** — and any change that could
  strand a session (a password change/reset, a disable, a delete) **revokes that user's sessions** through the
  shared `SessionStore` (fleet-wide). **Account protection** is opt-in: a failed-login **lockout with exponential
  backoff** (`vellum.auth.local.max-login-failures`, keyed per-username) and a **password policy** (a length floor
  + optional breached/common deny list, `vellum.auth.local.min-password-length` / `-password-denylist`), both off
  by default.

Each provider's required keys are validated at boot — an `ldap` provider with no URL or a DN pattern missing
`{0}`, an `oidc` provider with no issuer/audience/JWKS URI, or a `local` provider with a work factor below the
safe floor, fails fast rather than at the first login. The **authorization** backend is independently pluggable
through the `launch(Config, DataSource, AuthorizationStrategy)` overload (e.g. LDAP-group- or policy-service-based
authz).

**Scope of `oidc`:** RSA (`RS256/384/512`), ECDSA (`ES256/384/512`), and EdDSA (`Ed25519`) token signatures —
the families OIDC providers use. It verifies tokens the client already holds (no ROPC/password grant, no token
exchange), so Vellum stays out of the password path.

**Still a composition-root concern:** a provider Vellum doesn't ship — a header-trust reverse proxy, an
opaque-token (non-JWT) IdP, a bespoke scheme. Supply your own `AuthenticationStrategy` at the composition root
(see [Extending](#extending-authentication-and-authorization)). All shipped providers live in `repository-server`,
so the launcher selects them directly; a provider packaged in another module would register through its own SPI,
as the Hessian transport does (ADR 0001).

### Pepper: custody & rotation (the `local` provider)

The optional **pepper** is a single server-wide secret HMAC'd into every `local` password hash. Its whole value is
that it lives **outside the database**: a stolen DB (or a backup, or a read replica) without the pepper cannot be
brute-forced offline, even against weak passwords. That property only holds if custody keeps the two apart.

**Custody**
- Source it through the `SecretsProvider` seam — **`VELLUM_SECRET_AUTH_LOCAL_PEPPER`** by default (env), or a
  Vault/KMS binding — never as a plain `vellum.auth.local.pepper` value in a config file that could land in the
  same backup, image, or repo as the data. `ServerLauncher` resolves the secret first and falls back to the plain
  key only if it is unset.
- Store it where the **database backups do not reach** — a different secret store, KMS, or sealed secret — so a
  single leaked artifact never yields both halves. Treat it like a long-lived signing key: high-value, rarely
  touched, access-audited.
- It is held only in server memory and never written beside the verifier; the verifier string records the
  algorithm, iteration count, and salt, but **not** the pepper (see below).

**Rotation is a migration, not a hot swap.** Because the verifier does not record which pepper produced it, changing
the pepper — or **adding** one to a previously unpeppered deployment, or **removing** one — makes **every existing
`local` verifier fail to verify**: the HMAC under the new pepper cannot match a hash formed under the old. And there
is **no online re-pepper**: the server never holds the plaintext password, so it cannot verify-with-old-then-rehash-
with-new. (Rehash-on-login only upgrades the KDF *work factor*, which the verifier does record — not the pepper.)

To rotate:
1. Put the new pepper in the secret store and roll it out to every node (all nodes must agree, exactly as today —
   a fleet with mixed peppers rejects logins on the odd node out).
2. Force a credential reset for every `local` user — operator `resetPassword` (which also revokes the user's
   sessions), or user re-enrolment. The new verifier is then formed under the new pepper.
3. Until a given user's verifier is reset, that user **cannot log in**. Plan rotation as a maintenance event
   (phased resets, a window, or a "reset on next visit" flow), not a rolling config change.

**When you actually need to rotate.** The pepper guards against a DB-only leak, so:
- **DB leaked, pepper intact** — no offline crack is possible; rotating the pepper is not required (rotate the
  affected *passwords* if the plaintext hashes themselves are a concern).
- **Pepper leaked, DB intact** — no immediate crack (an attacker needs both halves); rotate at leisure, but budget
  the full reset above.
- **Both leaked** — rotating the pepper alone buys nothing (the attacker already has both); a full password reset
  is required regardless.

This is deliberately simpler than the tenant data-at-rest keyring, which **is** versioned (`VersionedPayloadCipher`,
generation-stamped) so ciphertext written under an old key still opens after rotation. The pepper guards one-way
verifiers that cannot be re-encrypted without the plaintext, so graceful rollover would require embedding a
pepper-id in the verifier and retaining old peppers for verification — an explicit non-goal today; the reset
migration above is the supported path.

---

## Deployment recipes

### 1. Standalone, in-memory (development / demo)

```bash
VELLUM_USERS="admin:s3cret,alice:pw,bob:pw"
VELLUM_OPERATORS="admin"
# no VELLUM_DB_URL  → single non-durable node; sessions and ACLs live in memory
```

### 2. Durable fleet (shared sessions + ACLs across nodes)

```bash
VELLUM_USERS="admin:…,alice:…"
VELLUM_OPERATORS="admin"
VELLUM_DB_URL="jdbc:postgresql://db:5432/vellum"
VELLUM_DB_USER="vellum"
VELLUM_SECRET_DB_PASSWORD="…"          # via the SecretsProvider, not plain config
# → JdbcSessionStore + JdbcAclStore: a login or grant on any node is honored on all
```

### 3. TLS per port

```bash
VELLUM_REPOSITORY_TLS_KEYSTORE="/etc/vellum/repo.p12"   # public cert for clients
VELLUM_REPOSITORY_TLS_PASSWORD="…"
VELLUM_ADMIN_TLS_KEYSTORE="/etc/vellum/admin.p12"       # internal-CA cert for operators
VELLUM_ADMIN_TLS_PASSWORD="…"
```

### 4. LDAP authentication (config only)

```bash
VELLUM_AUTH_PROVIDER="ldap"
VELLUM_AUTH_LDAP_URL="ldaps://ldap.corp:636"                 # prefer ldaps:// — credentials cross the wire
VELLUM_AUTH_LDAP_DN_PATTERN="uid={0},ou=people,dc=corp"      # {0} = the RFC 4514-escaped username
VELLUM_OPERATORS="alice,bob"                                 # operator tier is directory usernames now
# vellum.users is unused for authentication under the ldap provider.
# → ServerLauncher wires LdapAuthenticationStrategy over JndiDirectoryBinder; the empty-password
#   anonymous-bind hole is closed up front. Combine with recipe 2 for shared sessions across a fleet.
```

### 5. OIDC / JWT bearer tokens (config only)

```bash
VELLUM_AUTH_PROVIDER="oidc"
VELLUM_AUTH_OIDC_ISSUER="https://idp.corp/realms/vellum"                              # expected iss
VELLUM_AUTH_OIDC_AUDIENCE="vellum"                                                    # expected aud
VELLUM_AUTH_OIDC_JWKS_URI="https://idp.corp/realms/vellum/protocol/openid-connect/certs"
VELLUM_AUTH_OIDC_USERNAME_CLAIM="preferred_username"                                  # optional; falls back to sub
VELLUM_OPERATORS="alice,bob"                                                          # operator tier = token principals
# The client obtains a token from the IdP out-of-band and presents it as the password:
#   client.login("", "<id_or_access_token>")
# → ServerLauncher verifies the RSA/ECDSA/EdDSA (RS*/ES*/EdDSA) signature against the cached JWKS, then iss/aud/exp, offline.
```

### 6. Local username/password store (config only)

```bash
VELLUM_AUTH_PROVIDER="local"
VELLUM_DB_URL="jdbc:postgresql://db.corp/vellum"          # fleet mode → JdbcCredentialStore shared across nodes
VELLUM_AUTH_LOCAL_PBKDF2_ITERATIONS="600000"             # work factor; raising it rehashes each user on next login
VELLUM_SECRET_VELLUM_AUTH_LOCAL_PEPPER="<server-secret>"  # optional pepper, HMAC'd in; never stored beside the hash
VELLUM_AUTH_LOCAL_BOOTSTRAP_USERNAME="root"              # seed one admin once, when absent…
VELLUM_SECRET_VELLUM_AUTH_LOCAL_BOOTSTRAP_PASSWORD="<pw>" # …password via a secret, not plain config
VELLUM_AUTH_LOCAL_MAX_LOGIN_FAILURES="5"                 # opt-in: lock after 5 failures (exponential backoff)
VELLUM_AUTH_LOCAL_MIN_PASSWORD_LENGTH="10"               # opt-in: reject new passwords shorter than 10
VELLUM_AUTH_LOCAL_PASSWORD_DENYLIST="password,123456789" # opt-in: reject these (breached/common), case-insensitive
VELLUM_OPERATORS="root"
# Operators manage users on the admin port (AdminHttpClient / /admin/users*): create, reset, enable/disable,
# delete, list — and any user can change their own password (/admin/users/self-password). A password change,
# reset, disable, or delete revokes that user's sessions.
# The client presents the username/password on login exactly as with the memory provider:
#   client.login("root", "<pw>")
# → ServerLauncher verifies against the salted PBKDF2 verifier; a below-target verifier is rehashed on success.
#   Passwords are stored only as one-way verifiers (+ optional pepper), never recoverable. TLS required.
```

### 7. A provider Vellum doesn't ship (custom) — composition root

```java
// For a scheme with no vellum.auth.provider value (header-trust proxy, EC-signed/opaque tokens, …):
// supply your own AuthenticationStrategy and assemble the node.
AuthenticationStrategy custom = new MyAuthenticationStrategy(/* … */);   // your implementation
SessionManager sessions = new SessionManager(custom, new JdbcSessionStore(dataSource));
AuthorizationStrategy acl = new AclAuthorizationStrategy(new JdbcAclStore(dataSource));
SecuredRepositoryService service = new SecuredRepositoryService(repositoryService, sessions, acl);
// … then mount `service` behind the HTTP transport as ServerLauncher does.
```

---

## Extending authentication and authorization

All four seams are interfaces in `repository-core.security`; you provide an implementation and wire it at the
composition root. None of them require touching the server internals.

- **`AuthenticationStrategy`** — `String authenticate(Credentials)`: return the username or throw
  `AuthenticationException`. LDAP (`LdapAuthenticationStrategy` + a `DirectoryBinder`), OIDC/JWT
  (`JwtBearerAuthenticationStrategy` + a `JwkSource`), and local (`LocalPasswordAuthenticationStrategy` +
  `CredentialStore`/`PasswordHasher`) already implement it and are config-selectable; a header-trust proxy or a
  bespoke IdP plugs in here. The shipped strategies factor their one external touch out behind a seam
  (`DirectoryBinder` / `JwkSource` / `CredentialStore`+`PasswordHasher`), so the token/DN/hash policy is
  unit-testable without a live server.
- **`AuthorizationStrategy`** — `void authorize(Session, projectId, Action)`: throw `AccessDeniedException` to
  deny. Swap the whole model (e.g. group-based or attribute-based) here; pass it via
  `ServerLauncher.launch(config, ds, authorization)`.
- **`AclStore`** — keep the ACL *logic* (`AclAuthorizationStrategy`) but change *where grants live*
  (`roleOf` / `put` / `remove` / `grantsFor`). `InMemoryAclStore` and `JdbcAclStore` ship; a REST- or
  directory-backed store is a drop-in.
- **`SessionStore`** — `save` / `find` / `delete`: change where sessions live. `JdbcSessionStore` makes them
  fleet-wide; a Redis-backed store would be a drop-in.

Because these are core SPIs with no server dependency, a custom strategy compiles against `repository-core`
alone and is injected where the node is assembled.

---

## Trust boundaries & posture

A node exposes up to three ports, with **different** trust properties — treat them as distinct surfaces:

| Port | Enforcement | Intended exposure |
|---|---|---|
| **Repository** (`vellum.repository.port`) | Full: session authentication + per-project ACL on every call | Client-facing; TLS recommended |
| **Admin** (`vellum.admin.port`) | Session + **server-operator** role + full audit trail | Operators only; internal network / internal-CA TLS |
| **Hessian RPC** (`vellum.hessian.port`, optional) | **None per call** — no session, no ACL | **Trusted network only**; off by default |

Key posture points for review:

- **The Hessian port is unauthenticated by design.** It carries no per-call session; anything reachable on it can
  call the repository. Enable it only on a trusted/internal segment, prefer TLS, and never expose it to clients
  (see [deployment.md](deployment.md) §Security posture).
- **Secrets stay out of config.** The DB password resolves through a `SecretsProvider` (`VELLUM_SECRET_*`); plain
  config values are a dev fallback. The keyring master (`vellum.keyring.master`) similarly gates at-rest crypto.
- **TLS is per-port and independent**, so the client cert and the operator cert can come from different CAs.
- **Auth events are audited.** Logins and authentication failures are recorded; admin actions are audited
  individually on the operator tier.
- **Sessions expire** (30-min default lease) and are validated on every call — a leaked token is bounded in time,
  and revocation is immediate in fleet mode (delete from the shared `SessionStore`).
- **OIDC tokens are verified offline.** Under the `oidc` provider a login carries an IdP-issued JWT; Vellum checks
  its RSA/ECDSA/EdDSA signature against the cached JWKS, then `iss`/`aud`/`exp` — no per-login IdP round trip, and
  Vellum never handles the user's password. A leaked token is bounded by its own `exp` *and* Vellum's session TTL.
  The empty-token and unsigned (`none`-alg) cases are rejected up front.
- **Local passwords are stored one-way.** Under the `local` provider Vellum holds salted **PBKDF2 verifiers**
  (never recoverable passwords), with an optional out-of-band **pepper** so a stolen database alone can't be
  cracked, constant-time comparison, and dummy-hash timing for unknown users. The work factor is tunable and
  upgrades on next login. This is a new sensitive-data-at-rest surface the external-IdP providers don't create —
  backups now carry verifiers; hashing + pepper is the mitigation.
- **Credential changes revoke sessions.** A local user's password change or reset, a disable, or a delete
  **removes all of that user's sessions** from the (shared) `SessionStore` — immediate and fleet-wide — so an
  outstanding token cannot outlive the credential it was issued against. Self-service change logs the user out
  everywhere, and every operator user-admin action is audited on the operator tier.
- **Brute force is throttled, weak passwords are refused** (opt-in). With `vellum.auth.local.max-login-failures`
  set, repeated failures lock the account with **exponential backoff** — chosen over a permanent hard lock, which
  would let an attacker deny a victim service. With a password policy set, new passwords must clear a length floor
  and an optional deny list (NIST 800-63B: length + breach screening, *not* forced composition/rotation). Lockout
  is **fleet-shared over the datasource** (`JdbcLoginThrottle`) in fleet mode — so an attacker can't reset backoff
  by rotating nodes — and per-node in-memory for a standalone node; both compute identical windows.

Known gaps worth tracking (honest, not hidden):

- Config-selectable auth ships **`memory`, `ldap`, `oidc`, and `local`**; `oidc` covers RSA-/ECDSA-/EdDSA-signed
  JWTs, and `local` covers Vellum's own PBKDF2-hashed username/password store with an audited operator-tier user
  lifecycle, self-service change, and opt-in lockout/backoff (fleet-shared over the datasource) + password policy
  (**ADR 0003 fully implemented**). Opaque (non-JWT) tokens, ROPC/token-exchange
  flows, and header-trust proxies still require composing the node yourself (see
  [External identity providers](#external-identity-providers--config-selectable-ldap-oidc-local)).
- Per-project ACL only; there is no group/attribute model in the shipped strategy (extend `AuthorizationStrategy`
  if you need one).
- The Hessian port trades authentication for a trusted-network assumption — that assumption must hold operationally.

---

## Where this is verified

Each area is backed by a passing test; cite these when reviewing, and treat them as executable samples.

| Area | Test | Module |
|---|---|---|
| End-to-end authN → session → per-action authZ, with denials | `example.SecurityAndAuthorizationSyncTest` | `repository-integration-tests` |
| Shared sessions across a fleet | `example.SharedSessionAndQuotaSyncTest` | `repository-integration-tests` |
| Config selects the IdP (`memory`/`ldap`/`oidc`/`local`), incl. real LDAP bind + OIDC token verify + local bootstrap + boot validation | `launch.ServerLauncherAuthTest` | `repository-server` |
| OIDC JWT verification: RSA + ECDSA + EdDSA signature, `iss`/`aud`/`exp`, principal, alg/kid rejects | `security.server.JwtBearerAuthenticationStrategyTest` | `repository-server` |
| JWKS fetch/cache/rotation over real HTTP | `security.server.HttpJwkSourceTest` | `repository-server` |
| Local password hashing: salt, verify, rehash, pepper (PBKDF2) | `security.Pbkdf2PasswordHasherTest` | `repository-core` |
| Local provider: success/wrong/unknown/disabled + rehash-on-login | `security.server.LocalPasswordAuthenticationStrategyTest` | `repository-server` |
| Fleet-wide credential store | `security.server.JdbcCredentialStoreTest` | `repository-server` |
| Local user lifecycle: create/reset/change/enable/delete/list + session-revoke callback | `security.server.LocalUserAdminTest` | `repository-server` |
| Operator user-admin: gating, audit, not-configured, self-service change | `admin.AdminControlApiTest` | `repository-server` |
| Session revocation by user (in-memory + JDBC) | `security.SessionRevocationTest`, `security.server.JdbcSessionRevocationTest` | `repository-core` / `-server` |
| Operator user-admin end-to-end over HTTP (create/reset/disable/self-change → revoke) | `it.transport.AdminUserManagementHttpTest` | `repository-integration-tests` |
| Failed-login lockout with exponential backoff (per-node + fleet-shared JDBC) | `security.InMemoryLoginThrottleTest`, `security.server.JdbcLoginThrottleTest`, `LocalPasswordAuthenticationStrategyTest` | `repository-core` / `-server` |
| Password policy: length floor + case-insensitive deny list | `security.BasicPasswordPolicyTest`, `security.server.LocalUserAdminTest` | `repository-core` / `-server` |
| LDAP auth against a real directory (search-then-bind) | `security.server.LdapAuthenticationTest` | `repository-server` |
| LDAP + H2 wired together | `security.server.LdapH2IntegrationTest` | `repository-server` |
| Fleet-wide ACL store | `security.server.JdbcAclStoreTest` | `repository-server` |
| Fleet-wide session store | `security.server.JdbcSessionStoreTest` | `repository-server` |
| ACL role resolution / rank rules | `server.AclRoleResolverTest` | `repository-server` |
| Config → assembled node (users, operators, secrets, TLS, fleet) | `launch.ServerLauncherTest` | `repository-integration-tests` |

---

## See also

- [config-reference.md](config-reference.md) — the full `vellum.*` key catalogue and live-retuning surface.
- [admin-control.md](admin-control.md) — the operator control surface the server-operator role gates.
- [user-lifecycle.md](user-lifecycle.md) — runbook: provision, disable/enable, and deprovision users & passwords, per provider.
- [deployment.md](deployment.md) — ports, TLS, the session header, and the Hessian security posture.
- [ADR 0007](adr/0007-multi-factor-authentication.md) — MFA options (delegate for `oidc`/`ldap`, TOTP for `local`); proposed sketch.
- **Spec §10** — the authoritative security model this document describes.
