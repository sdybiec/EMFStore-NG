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
| **Authentication** | `AuthenticationStrategy` | Are these credentials valid, and for whom? | `InMemoryAuthenticationStrategy` (a `username → password` map) | `LdapAuthenticationStrategy` (LDAP search-then-bind) |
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
| `vellum.auth.provider` / `VELLUM_AUTH_PROVIDER` | `memory` | Selects the authentication provider: `memory` (the `vellum.users` map) or `ldap` (bind against a directory). |
| `vellum.auth.ldap.url` / `VELLUM_AUTH_LDAP_URL` | — | LDAP(S) provider URL — **required** when `vellum.auth.provider=ldap` (e.g. `ldaps://ldap.corp:636`). |
| `vellum.auth.ldap.dn-pattern` / `VELLUM_AUTH_LDAP_DN_PATTERN` | — | Bind-DN pattern with `{0}` for the username — **required** for `ldap` (e.g. `uid={0},ou=people,dc=corp`). |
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

### External identity providers — LDAP is config-selectable

`ServerLauncher` selects the authentication provider from **`vellum.auth.provider`**: `memory` (the default,
username→password from `vellum.users`) or **`ldap`**, which binds each login against a directory with
`LdapAuthenticationStrategy` over `JndiDirectoryBinder`. Setting `vellum.auth.provider=ldap` plus
`vellum.auth.ldap.url` and `vellum.auth.ldap.dn-pattern` is all it takes — **no composition-root Java**
(see [recipe 4](#4-ldap-authentication-config-only)). The `ldap` keys are validated at boot: an LDAP provider
with no URL, no DN pattern, or a pattern missing the `{0}` placeholder fails fast rather than at the first login.

The **authorization** backend is independently pluggable through the `launch(Config, DataSource, AuthorizationStrategy)`
overload (e.g. LDAP-group- or policy-service-based authz).

**Still a composition-root concern:** a provider Vellum doesn't ship — OIDC/JWT, a header-trust proxy, a bespoke
IdP. There is no `oidc` value for `vellum.auth.provider`; supply your own `AuthenticationStrategy` at the
composition root (see [Extending](#extending-authentication-and-authorization)). Both shipped providers live in
`repository-server`, so the launcher selects them directly; a provider packaged in another module would register
through its own SPI, as the Hessian transport does (ADR 0001).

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

### 5. A provider Vellum doesn't ship (OIDC / custom) — composition root

```java
// No vellum.auth.provider value selects OIDC; supply your own AuthenticationStrategy and assemble the node.
AuthenticationStrategy oidc = new MyOidcAuthenticationStrategy(issuer, audience);   // your implementation
SessionManager sessions = new SessionManager(oidc, new JdbcSessionStore(dataSource));
AuthorizationStrategy acl = new AclAuthorizationStrategy(new JdbcAclStore(dataSource));
SecuredRepositoryService service = new SecuredRepositoryService(repositoryService, sessions, acl);
// … then mount `service` behind the HTTP transport as ServerLauncher does.
```

---

## Extending authentication and authorization

All four seams are interfaces in `repository-core.security`; you provide an implementation and wire it at the
composition root. None of them require touching the server internals.

- **`AuthenticationStrategy`** — `String authenticate(Credentials)`: return the username or throw
  `AuthenticationException`. This is where an OIDC/JWT verifier, a header-trust proxy integration, or a bespoke
  IdP plugs in. For LDAP, reuse `LdapAuthenticationStrategy` and supply a `DirectoryBinder` (the production one
  is `JndiDirectoryBinder`; substitute a fake in tests).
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

Known gaps worth tracking (honest, not hidden):

- Config-selectable auth ships **`memory` and `ldap`** only; any other provider (OIDC/JWT, custom) still requires
  composing the node yourself (see [External identity providers](#external-identity-providers--ldap-is-config-selectable)).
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
| Config selects the IdP (`memory`/`ldap`), incl. a real LDAP bind + boot validation | `launch.ServerLauncherAuthTest` | `repository-server` |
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
- [deployment.md](deployment.md) — ports, TLS, the session header, and the Hessian security posture.
- **Spec §10** — the authoritative security model this document describes.
