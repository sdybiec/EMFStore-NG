# ADR 0007 — Multi-factor authentication (MFA) options

- **Status:** Proposed — options sketch, not yet scheduled
- **Date:** 2026-08-15
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0003](0003-local-credential-store.md) (the `local` provider — the PBKDF2 verifier, pepper,
  lockout, and user-lifecycle surface a second factor would extend),
  [authentication-and-access-control.md](../authentication-and-access-control.md) (the provider model, the
  provider chain / break-glass, the login lifecycle, and the audit trail this builds on)

---

## Context

Vellum authenticates through a pluggable `AuthenticationStrategy` selected by `vellum.auth.provider`, which now
takes an **ordered chain** (e.g. `ldap,local` — a directory primary with a local break-glass fallback). The shipped
providers are `memory` (dev stub), `ldap` (directory bind), `oidc` (verify an IdP-issued JWT the client already
holds), and `local` (Vellum as its own username/password IdP: PBKDF2 verifiers, optional pepper, failed-login
lockout on by default, a password policy, and an audited create/reset/disable/delete + self-service
change-password lifecycle).

Every one of these authenticates with **a single knowledge factor** — a password (or, for `oidc`, a bearer token).
There is no second factor anywhere. The question this ADR frames: *should Vellum add MFA, and where?*

Five facts shape the answer:

1. **Login is a single, stateless round-trip.** `POST /login` takes `{username, password}` and returns
   `{sessionId, username}`; `SessionManager` issues a bounded session (fleet-shared via `JdbcSessionStore`). There
   is no challenge/continuation step in the protocol, and the client surface is thin and everywhere —
   `RepositoryHttpClient.login`, the kit, the CLI, and the RCP `ConnectDialog`. Any second factor that is not
   folded into the password touches the wire protocol *and* every client.

2. **The external providers already have an MFA story — someone else's.** For `oidc`, the IdP authenticates the
   user (MFA included) and issues the token; Vellum only verifies it. For `ldap`, MFA is normally a fronting IdP
   or an LDAP+RADIUS/OTP overlay. In both cases the second factor lives *outside* Vellum by design.

3. **`local` is the gap, and it is the one Vellum owns.** `local` exists precisely for airgapped / self-contained
   / "no external IdP" deployments — the same deployments that cannot outsource MFA to an IdP. If MFA matters for
   `local`, Vellum has to provide it.

4. **A second-factor secret is reversible, unlike a password verifier.** A TOTP shared secret must be *recomputed*
   on every login, so it cannot be one-way hashed like a password. Vellum already has the right tool: the tenant
   keyring (`VersionedPayloadCipher`, generation-stamped envelope encryption) that rotates gracefully — the
   opposite of the pepper's one-way, reset-to-rotate story (ADR 0003 / the custody & rotation note).

5. **The RCP client is native, not a browser.** The workbench is an SWT desktop app. Anything that assumes a
   browser ceremony (WebAuthn/passkeys) has no natural home there today.

## Decision (proposed)

A staged direction, offered for ratification rather than committed:

1. **External providers (`oidc`, `ldap`): delegate MFA to the identity provider — build nothing in Vellum.**
   Document `oidc` as the MFA-required path. Optionally add a cheap, high-value check: *require* that the IdP
   performed MFA by asserting the token's `amr`/`acr` claim against a configured value
   (`vellum.auth.oidc.required-acr`), so a deployment can insist the IdP stepped up without Vellum implementing a
   factor.

2. **`local` provider: adopt TOTP (RFC 6238) as the shipped second factor,** using a **challenge-response** login
   extension (option **B2** below), the shared secret **encrypted at rest via the keyring**, **mandatory recovery
   codes** (one-time, hashed like passwords), the second-factor step **rate-limited and audited** like the first,
   and **enforcement configurable** per deployment. Phase it: enrol + verify + recovery first; enforcement policy
   and operator-only mode second.

3. **Defer WebAuthn/FIDO2** to a future web-client ADR; **reject email/SMS OTP** (no gateway, weaker, against the
   airgapped ethos).

The rest of this record is the options behind that direction.

## Options considered

### A. Delegate everything to an external IdP (no Vellum MFA)

Tell MFA-requiring deployments to use `oidc` (or front `ldap` with an MFA-capable IdP); keep `local` password-only.

- **Pros:** zero new code; leans on mature, audited IdP MFA; no protocol or client change.
- **Cons:** leaves `local` — the airgapped, no-external-IdP case — with no second factor at all, which is exactly
  the population that cannot adopt an IdP. Does not answer the question for the provider that needs it most.
- **Verdict:** correct *for the external providers*, insufficient on its own. Adopted as part 1 of the decision.

### B. TOTP (RFC 6238) for the `local` provider

A per-user enrolled shared secret; after the password verifies, a 6-digit time-based code is required. The open
choice is the **protocol shape**:

- **B1 — combined secret** (append the code to the password, one round-trip, no protocol change). Cheapest, but
  conflates the two factors, breaks password managers and the self-service change-password flow, and cannot carry
  an interactive challenge. Rejected.
- **B2 — challenge-response** (recommended). A correct password returns `202 { mfaRequired, challengeId }` instead
  of a session; the client answers with the code at `POST /login/mfa` (carrying `challengeId`) and receives the
  session. Clean separation, extends to other factors later, and the challenge is short-lived and single-use.
  Costs a genuine protocol step and a matching ripple through `RepositoryHttpClient` / the kit / the RCP
  `ConnectDialog` (a second prompt).
- **B3 — optional field on the initial login** (`{username, password, otp?}`, one round-trip). Simpler than B2,
  but the client must know MFA is required up front or always render the field, and it does not generalise to an
  interactive challenge. A reasonable minimal fallback if B2's protocol change is judged too costly.

Supporting pieces common to any B variant:

- **Secret storage:** the TOTP shared secret is reversible, so it is **encrypted with the tenant keyring**
  (versioned envelope, rotates gracefully) — never hashed, never in plain config. Enrolment state is **fleet-shared**
  (a JDBC store beside credentials/sessions).
- **Enrolment:** a standard `otpauth://totp/…` URI (rendered as a QR in the RCP / returned by the admin API),
  self-service or operator-initiated.
- **Recovery:** a set of **one-time recovery codes**, hashed like passwords, shown once at enrolment — the account
  is unusable-without-device otherwise, which is fatal for a break-glass account (see cross-cutting concerns).
- **Replay & brute force:** reject a code already used within its window; **rate-limit** the second-factor step via
  the existing `LoginThrottle` (a 6-digit code is trivially brute-forceable without it).

- **Verdict:** the shipped second factor for `local`. Adopted as part 2, with shape **B2** (B3 as the fallback).

### C. WebAuthn / FIDO2 passkeys

The strongest option (phishing-resistant, hardware-backed). But the ceremony assumes a browser/platform
authenticator API the native SWT workbench does not have, and the protocol is heavy. Better suited to a future web
client.

- **Verdict:** deferred to a future ADR, not rejected on merit.

### D. Email / SMS one-time codes

- **Verdict:** rejected. Requires a mail/SMS gateway Vellum deliberately does not have (airgapped ethos), and is
  weaker than TOTP (SIM-swap, deliverability, no offline operation).

## Cross-cutting concerns (apply to whichever local factor is chosen)

- **Protocol & client ripple.** The single biggest cost. Today's login is one stateless call; B2 makes it two and
  touches every client. This is the crux of B1-vs-B2-vs-B3 and the main reason to sketch before building.
- **Break-glass interaction (the chain, ADR 0003 / provider precedence).** If MFA is *enforced* on `local` and
  `local` is the break-glass fallback behind an IdP, a lost TOTP device during an IdP outage would defeat
  break-glass entirely. Mitigation is non-negotiable: **recovery codes are mandatory**, and a deployment may
  additionally mark a designated break-glass account MFA-exempt by explicit config (with the trade-off recorded).
- **Enforcement policy.** Per-deployment: require MFA for all `local` users, opt-in per user, or require it only
  for the **server-operator** role. New `vellum.auth.local.mfa.*` keys, validated at boot like the other provider
  keys.
- **Lockout & audit reuse (#2 / #7).** The second-factor step must feed the same failed-login lockout and emit
  audit events (`mfa-challenge` / `mfa-success` / `mfa-failure`) alongside the existing `login-*` trail.
- **Fleet correctness.** Enrolment state and the used-code replay guard must be fleet-shared (JDBC), exactly as
  credentials, sessions, and ACLs already are, or MFA is bypassable by hitting a different node.
- **Session semantics.** MFA gates session *establishment*; the existing bounded TTL + revocation already bound
  the blast radius. Step-up re-authentication for sensitive operations is a possible future, explicitly out of
  scope here.

## Consequences

**If adopted as proposed**

- The external-provider answer costs almost nothing (documentation, plus an optional `acr`/`amr` assertion) and
  uses the IdP's MFA rather than reimplementing it.
- `local` gains a real, standard second factor (TOTP) that works offline and airgapped, reusing existing seams —
  the keyring for the secret, `LoginThrottle` for rate-limiting, the audit trail, and the JDBC fleet-shared store
  pattern — so the net-new surface is enrolment/recovery and one protocol step, not a new subsystem.

**Costs / risks**

- A **protocol change** to login (B2) that ripples to `RepositoryHttpClient`, the kit, the CLI, and the RCP
  `ConnectDialog`; B3 avoids it at the cost of generality.
- A **new sensitive, reversible secret at rest** (the TOTP seed) — mitigated by keyring encryption, but a real
  posture addition beyond the one-way password verifier.
- **Recovery and break-glass become load-bearing:** get recovery codes and the break-glass exemption wrong and MFA
  either locks admins out or is trivially bypassed.
- **WebAuthn deferral** means the strongest, phishing-resistant option waits on a web client.

**Neutral / watch-items**

- MFA adds a login round-trip and a small latency cost on the second factor; negligible next to the PBKDF2 work
  factor.
- The `oidc` `acr`/`amr` assertion depends on the IdP populating those claims correctly — verify per deployment.

## References

- [ADR 0003 — Local username/password credential store](0003-local-credential-store.md)
- [authentication-and-access-control.md](../authentication-and-access-control.md) — provider model, provider chain
  / break-glass, login lifecycle, pepper custody & rotation, audit trail
- RFC 6238 (TOTP), RFC 4226 (HOTP); W3C WebAuthn Level 2 (for the deferred option C)
