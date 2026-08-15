# User Provisioning & Deprovisioning (runbook)

A task-oriented guide to **creating, disabling, and removing user accounts and passwords** in Vellum. For the
concepts behind it — the provider model, the role vocabulary, the login lifecycle — see
[authentication-and-access-control.md](authentication-and-access-control.md); for the operator control surface this
runbook drives (ports, operator login, the audit trail), see [admin-control.md](admin-control.md).

> **The one thing to know first:** whether Vellum provisions users at all depends on the active
> `vellum.auth.provider`. Only the **`local`** provider stores users *in Vellum* and gives you a lifecycle API.
> With `ldap`/`oidc`, identities live in the directory/IdP and you provision them **there**; Vellum never creates
> or deletes those accounts.

## Which provider are you running?

| `vellum.auth.provider` | Where users live | Provision / deprovision |
|---|---|---|
| `local` | Vellum's own credential store (PBKDF2 verifiers) | The operator lifecycle API in this runbook |
| `memory` | `vellum.users` config (`user:pw,…`) | Edit config + restart — **development only** |
| `ldap` | The directory | In the directory; Vellum only binds |
| `oidc` | The external IdP | At the IdP; Vellum only verifies a token |

A chain such as `ldap,local` (see the [break-glass note](authentication-and-access-control.md#external-identity-providers--config-selectable-ldap-oidc-local))
uses this runbook for its **`local`** members only.

---

## Prerequisites (for the `local` lifecycle)

1. **The active provider chain includes `local`** (`vellum.auth.provider=local`, or e.g. `ldap,local`).
2. **You hold the server-operator role.** Operators are the usernames in `vellum.operators` (default: the first
   user). The operator role is separate from any project ACL.
3. **The operator admin port** (`vellum.admin.port`, default `8081`) is reachable, over **TLS in production** — the
   password crosses the wire on login and on create/reset.
4. **An operator session.** Log in once and reuse the returned `sessionId` as the `X-Session-Id` header. All
   `/admin/*` calls below assume it:

   ```bash
   ADMIN=https://vellum.example.com:8081
   SID=$(curl -fsS "$ADMIN/login" -H 'Content-Type: application/json' \
          -d '{"username":"root","password":"…"}' | jq -r .sessionId)
   auth=(-H "X-Session-Id: $SID")
   ```

Every operation below is **operator-gated and audited** (an `AuditEvent` under your username, correlated by trace
id), and every mutation that could strand a session **revokes that user's sessions fleet-wide** through the shared
`SessionStore` — so access changes take effect immediately, not at token expiry. The Java equivalents are on
[`AdminHttpClient`](../repository-client/src/main/java/com/humanfactor/emf/repository/transport/http/client/AdminHttpClient.java)
(`admin.login(u,p)` then `admin.useSession(sid)`).

---

## `local` provider runbook

> **Two ways to drive this.** The steps below use the admin HTTP API (`curl` / `AdminHttpClient`) and are the
> scriptable, headless path. The **Vellum Workbench** also ships a **User Management** view (Developer perspective →
> *Vellum Administration → User Management*, or *Window ▸ Show View*): sign in as an operator once, then create,
> reset-password, enable/disable, and delete users from a table — the same operations, GUI-driven. The rest of this
> section documents the API each of those buttons calls.

### 0. Bootstrap the first admin (one time)

Before any operator exists, seed one from config. On boot Vellum creates this user **only if it is absent** (the
seed is idempotent and skipped forever after):

```bash
VELLUM_AUTH_PROVIDER=local
VELLUM_AUTH_LOCAL_BOOTSTRAP_USERNAME=root
VELLUM_SECRET_AUTH_LOCAL_BOOTSTRAP_PASSWORD=…   # prefer VELLUM_SECRET_* over a plain value
VELLUM_OPERATORS=root                            # grant the seeded user the operator role
```

Then log in as `root` and provision the real accounts below. Rotate or remove the bootstrap password from the
environment once real operators exist — it is only ever consulted to seed a *missing* user.

### 1. Provision a user (create)

```bash
curl -fsS "$ADMIN/admin/users" "${auth[@]}" -H 'Content-Type: application/json' \
     -d '{"username":"alice","password":"<initial-password>"}'
# → {"ok":true,"action":"user-create","username":"alice"}
```

`AdminHttpClient`: `createUser("alice", "<initial-password>")`.

- The password is validated against the **password policy** (length floor + breach/common deny-list, if
  configured) and stored **only as a one-way PBKDF2 verifier** (+ optional server pepper) — never recoverably.
- The account is created **enabled**. Have the user set their own password afterwards (step 3).

### 2. Set / reset a user's password (operator)

```bash
curl -fsS "$ADMIN/admin/users/alice/password" "${auth[@]}" -H 'Content-Type: application/json' \
     -d '{"password":"<new-password>"}'
# → {"ok":true,"action":"user-reset-password","username":"alice"}
```

`AdminHttpClient`: `resetUserPassword("alice", "<new-password>")`.

- No old-password check (this is the *operator* reset — use it for a locked-out or forgetful user).
- Validated against the password policy; **revokes alice's sessions** so she re-authenticates with the new one.

### 3. Change your own password (self-service)

Any authenticated user — not just operators — can rotate their own password:

```bash
curl -fsS "$ADMIN/admin/users/self-password" -H "X-Session-Id: $ALICE_SID" \
     -H 'Content-Type: application/json' \
     -d '{"oldPassword":"…","newPassword":"…"}'
# → {"ok":true,"action":"user-change-password"}
```

`AdminHttpClient`: `changeOwnPassword(old, new)`. In the workbench this is **Vellum ▸ Change Password…**. The
server verifies the old password, enforces the policy, and **logs the user out of every session** — they reconnect
with the new password.

### 4. Disable / re-enable a user (soft deprovision)

Keeps the account and its history but blocks login — the reversible way to cut off access (leave of absence,
suspected compromise, offboarding-in-progress):

```bash
# disable
curl -fsS "$ADMIN/admin/users/alice/enabled" "${auth[@]}" -H 'Content-Type: application/json' \
     -d '{"enabled":false}'
# re-enable
curl -fsS "$ADMIN/admin/users/alice/enabled" "${auth[@]}" -H 'Content-Type: application/json' \
     -d '{"enabled":true}'
```

`AdminHttpClient`: `setUserEnabled("alice", false)` / `true`. **Disabling revokes alice's sessions**; a disabled
user's login is refused until re-enabled.

### 5. Deprovision a user (delete)

The hard removal — deletes the credential outright:

```bash
curl -fsS "$ADMIN/admin/users/alice/delete" "${auth[@]}" -H 'Content-Type: application/json' -d '{}'
# → {"ok":true,"action":"user-delete","username":"alice"}
```

`AdminHttpClient`: `deleteUser("alice")`. **Revokes alice's sessions** immediately. Deletion removes only the
credential; a user's project-ACL grants are managed separately (see [admin-control.md](admin-control.md)) — revoke
those as part of offboarding if they should not outlive the account.

> **Prefer disable to delete for offboarding** when you may need an audit trail or a temporary lockout you can
> reverse. Delete is irreversible: the username can later be re-created, but it is a new account.

### 6. List / audit

```bash
curl -fsS "$ADMIN/admin/users" "${auth[@]}"     # → {"users":[{"username":"alice","enabled":true}, …]}
```

`AdminHttpClient`: `listUsers()` (username + enabled only — **never** password material). Every create/reset/
enable/disable/delete, plus every login outcome (`login-success` / `login-failure` / `login-locked`), lands in the
audit trail — read it with `GET /admin/audit?limit=N` (`recentAudit`).

---

## `memory` provider (development only)

Users are static config, plaintext and in-process — a dev stub, not for real use:

```bash
VELLUM_USERS="admin:s3cret,alice:pw-alice"   # user:password[,user:password]
VELLUM_OPERATORS="admin"
```

- **Provision / deprovision:** edit `vellum.users` and **restart** the node. There is no runtime API and no
  session revocation — a removed user simply cannot log in after the restart.
- Switch to `local` (or `ldap`/`oidc`) for anything beyond development.

## `ldap` / `oidc` providers (external identity)

Vellum provisions **nothing** here — it authenticates against an identity it does not own.

- **Provision / deprovision:** create or remove the account **in the directory or IdP**. For `oidc` the client
  presents a token the IdP issued; for `ldap` Vellum binds per login.
- **Deprovisioning caveat — sessions outlive the upstream change.** Because Vellum issues its own bounded session
  at login, disabling a user upstream does **not** immediately end an already-established Vellum session: an
  `oidc` bearer token is verified **offline** until it expires, and an `ldap`-backed session lives until its TTL.
  Plan deprovisioning around the session lifetime, or front the deployment with an IdP whose token/session
  lifetimes match your revocation SLA. (Only the `local` provider revokes live Vellum sessions on the spot, via
  steps 2/4/5 above.)

---

## Cross-cutting notes

- **Session revocation is immediate and fleet-wide** for `local` mutations (reset, disable, delete, self-change) —
  credentials and sessions are shared over the datastore (`JdbcCredentialStore` / `JdbcSessionStore`), so a change
  on any node is honored on all of them.
- **Ending a session vs. revoking sessions.** Two things end a session, both effective at once (not at TTL):
  - *A user ending their own* — the workbench **Disconnect** action (or `POST /logout` on the **repository** port,
    carrying the session's `X-Session-Id`) invalidates that one token server-side, so it can't be reused. It is
    best-effort and idempotent (an already-expired token is a no-op), and audited as a `logout` event. This is not
    a provider operation — it works whatever the auth provider, since it acts on the session, not the account.
  - *An operator deprovisioning* — a reset, disable, or delete (steps 2 / 4 / 5) **revokes every** session the user
    holds, whether or not they are online.
  TTL expiry is only the fallback for a session abandoned without a logout (e.g. the client process crashed).
- **Everything is audited.** Provisioning actions and login outcomes are queryable via `GET /admin/audit`.
- **Break-glass accounts.** In an `ldap,local` chain, the `local` account is the break-glass path. Keep it
  provisioned and its password in your secret store, and rehearse step 3/step 2 — a stale break-glass password is
  the failure you discover during an outage.
- **Pepper rotation forces a re-provision.** Rotating (or adding/removing) the server pepper invalidates every
  `local` verifier; the recovery is exactly step 2 (operator `resetPassword`) for each user — see
  [Pepper: custody & rotation](authentication-and-access-control.md#pepper-custody--rotation-the-local-provider).

## Endpoint quick reference (admin port)

| Action | Method & path | Body | `AdminHttpClient` |
|---|---|---|---|
| Operator login | `POST /login` | `{username, password}` | `login(u,p)` → `useSession(sid)` |
| List users | `GET /admin/users` | — | `listUsers()` |
| Create | `POST /admin/users` | `{username, password}` | `createUser(u,p)` |
| Reset password (operator) | `POST /admin/users/{u}/password` | `{password}` | `resetUserPassword(u,p)` |
| Change own password | `POST /admin/users/self-password` | `{oldPassword, newPassword}` | `changeOwnPassword(o,n)` |
| Disable / enable | `POST /admin/users/{u}/enabled` | `{enabled}` | `setUserEnabled(u,b)` |
| Delete | `POST /admin/users/{u}/delete` | `{}` | `deleteUser(u)` |
| Read audit | `GET /admin/audit?limit=N` | — | `recentAudit(sid, n)` |

## See also

- [authentication-and-access-control.md](authentication-and-access-control.md) — the provider model, provider
  chain / break-glass, login lifecycle, pepper custody & rotation.
- [admin-control.md](admin-control.md) — the operator control surface: ports, operator login, the audit API, CLI/UI.
- [ADR 0003](adr/0003-local-credential-store.md) — why the `local` store hashes, and the user-lifecycle design.
- [ADR 0007](adr/0007-multi-factor-authentication.md) — MFA options (a second factor would extend this lifecycle).
