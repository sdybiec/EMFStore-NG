# Governance: audit WORM/retention, data residency, legal hold

PROD-16 adds the compliance controls a regulated deployment needs: a tamper-evident, retention-floored audit
trail; per-tenant data residency; and a legal hold that overrides everything.

## WORM audit trail

[`WormAuditLog`](../repository-server/src/main/java/com/humanfactor/emf/repository/governance/WormAuditLog.java) is a
write-once-read-many audit log: records are **append-only** and **tamper-evident**. Each record carries the
SHA-256 hash of the running chain (`hash(prevHash, seq, event)`), so any alteration, reorder, or interior
deletion breaks every subsequent hash — [`verifyIntegrity`](../repository-server/src/main/java/com/humanfactor/emf/repository/governance/WormAuditLog.java)
(and the static `verifyChain`, for a persisted/exported chain) detects it.

```java
WormAuditLog audit = new WormAuditLog(RETENTION_MILLIS, legalHolds, AuditEvent::target);
audit.record(new AuditEvent("admin", now, "tenant-delete", "tenant:acme", "..."));
boolean intact = audit.verifyIntegrity();      // false if anyone rewrote history
int purged = audit.purgeExpired(now);          // removes only past-retention, non-held records; re-seals
```

`purgeExpired` enforces the **retention floor** — a record cannot be removed before its retention period —
and never removes one under legal hold. Survivors are re-sealed into a fresh contiguous chain, so the WORM
guarantee holds across a compliant purge. This is the audit-trail counterpart to the append-only version
history: add and read, never quietly rewrite the past.

## Data residency

[`ResidencyRegistry`](../repository-server/src/main/java/com/humanfactor/emf/repository/governance/ResidencyRegistry.java) pins
each tenant to a region and refuses to serve it from anywhere else:

```java
ResidencyRegistry residency = new ResidencyRegistry("eu-west")   // this node's region
        .pin("acme", "us-east")
        .pin("euCo", "eu-west");

residency.requireServable(tenantOf(projectId));   // throws ResidencyViolationException if out-of-region
```

Deploy **region-local fleets**, each configured with its own region over region-local stores; residency then
holds by construction, and `requireServable` (called before serving a tenant) is the belt-and-braces check
that regulated data never leaves its jurisdiction. An unpinned tenant is servable anywhere.

## Legal hold — overrides retention and crypto-shred

[`LegalHoldRegistry`](../repository-server/src/main/java/com/humanfactor/emf/repository/governance/LegalHoldRegistry.java) is the
**single authority** for holds, shared across the three subsystems so "on hold" means the same thing
everywhere:

| Subsystem | Behavior under a legal hold |
|---|---|
| **History retention** (`RetentionExecutor.withLegalHolds`) | a held project is **never pruned or GC'd** — retention is skipped and audited |
| **Tenant deletion** (`TenantLifecycle`) | a held tenant **cannot be crypto-shredded** — `delete` throws until the hold is released |
| **Audit purge** (`WormAuditLog`) | a held record is **never purged**, even past retention |

```java
LegalHoldRegistry holds = new LegalHoldRegistry();
TenantLifecycle lifecycle = new TenantLifecycle(keyring, escrow, audit, holds);   // shares the registry
RetentionExecutor retention = new RetentionExecutor(store, archive, audit).withLegalHolds(holds);

holds.place("acme");   // now: retention skips acme's projects, delete("acme") is refused, audit keeps its records
// ... litigation resolves ...
holds.release("acme"); // retention/deletion re-enabled
```

Legal hold sits **above** the erasure machinery: even Vellum's irreversible crypto-shred delete (PROD-10) and
its re-baseline retention (PROD-09) yield to it. `GovernanceControlsTest` and `WormAuditLogTest` prove each
override end to end.
