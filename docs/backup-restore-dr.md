# Backup, restore & disaster recovery

Vellum's durable state is an **append-only** set of versions plus per-branch head pointers, which makes
backup and recovery unusually simple: there is nothing to reconcile, only a log to copy and a chain to
verify (production-readiness PROD-05). This note is the operator runbook — what to back up, how to restore,
and the drilled key-DR path — with the RPO/RTO targets.

## What is backed up

| Layer | Tool | Captured? |
|---|---|---|
| Durable history — versions + branch heads + per-project metamodel id | [`server/persistence/StoreBackup`](../repository-server/src/main/java/com/humanfactor/emf/repository/server/persistence/StoreBackup.java) | **yes** — the data |
| Tenant keys (all generations) | key **escrow** ([`crypto/EscrowVault`](../repository-core/src/main/java/com/humanfactor/emf/repository/crypto/EscrowVault.java)) | **yes** — see [Key DR](#key-disaster-recovery) |
| Coordination tables — locks, commit tokens, cumulative quota counters | — | **no** (rebuilt / reset on restore) |

The coordination tables are **operational state**, not history: a restored node rebuilds them or starts
fresh. The tradeoff to accept and document:

- **idempotency-token dedup resets** — a client retry that spans the disaster could, in the worst case,
  re-apply a commit. In practice the optimistic base check catches it (the retried base is now stale).
- **cumulative quota usage resets** — post-restore usage counts from zero until the next window.

## The archive respects encryption at rest

`StoreBackup` serializes every version through the **same `VersionCodec` the store uses**. With an
[`EncryptingVersionCodec`](../repository-server/src/main/java/com/humanfactor/emf/repository/server/codec/EncryptingVersionCodec.java)
the archive is **ciphertext**, sealed under the tenant keys — exactly like the live store. Two consequences:

1. A backup file is not a plaintext leak; losing a backup tape does not expose model content.
2. **Restoring needs the tenant keys.** Data and keys are recovered *together* — which is the point of the
   drill below, and the same property that makes crypto-shred tenant deletion irreversible (destroy the
   keys and even the backups are inert).

## Backup

```java
StoreBackup backup = new StoreBackup(storeCodec);   // the SAME codec the store uses
try (OutputStream out = Files.newOutputStream(archivePath)) {
    backup.backup(store, out);                       // one portable archive of every project
}
```

The store is append-only, so a single pass is a consistent snapshot absent concurrent commits. Take the
backup on a **drained** node ([health-and-drain.md](health-and-drain.md)) for a clean cut, or accept that a
project committed mid-pass reflects its state when it was read.

**RPO (recovery point objective).** Set by backup cadence. Because the log is append-only, incremental
shipping is natural (append versions since the last archived sequence); with continuous archiving the RPO
approaches the last durably-committed version. A nightly full archive gives a 24h RPO; hourly, 1h.

## Restore

```java
StoreBackup backup = new StoreBackup(storeCodec);   // codec must have the tenant keys (see Key DR)
try (InputStream in = Files.newInputStream(archivePath)) {
    backup.restore(in, freshStore);                  // rebuild every project into an empty provider
}
```

Restore rebuilds each project (create at the root, append the rest **in sequence order** so every parent
link resolves) and restores every branch head. Forward `next()` child links are rebuilt from the
authoritative `previous()` pointers.

**RTO (recovery time objective).** Dominated by archive read + decode; linear in total versions, no replay
of external systems. For a fleet, restore is single-writer per store, then bring nodes up against it.

**Runbook**

1. Provision a fresh store (run schema migrations — [schema-migrations.md](schema-migrations.md)).
2. Recover the tenant keys ([Key DR](#key-disaster-recovery)) — **before** restore, or decode fails.
3. `StoreBackup.restore` the latest archive into the fresh store.
4. `StoreBackup.verify` the archive (or `IntegrityVerifier.verify` the restored store) — see
   [Verify](#integrity-verification).
5. Point a drained node at the store, run readiness probes, then admit traffic.

## Key disaster recovery

Losing the operational keyring must **not** mean losing the data. The operational
[`TenantKeyring`](../repository-core/src/main/java/com/humanfactor/emf/repository/crypto/TenantKeyring.java) is armed with
**escrow**: every data key it mints is wrapped under the escrow *public* key and parked in an
[`EscrowVault`](../repository-core/src/main/java/com/humanfactor/emf/repository/crypto/EscrowVault.java). The vault never
holds a usable key — only ciphertext openable by the offline escrow *private* key.

```java
// Recover the keyring from escrow with the custodian's private key, THEN restore the archive.
InMemoryTenantKeyring recovered =
        new EscrowRecoveryAgent(escrowPrivateKey).recover(vault, "acme");   // all generations
StoreBackup backup = new StoreBackup(new EncryptingVersionCodec(recovered, tenantOf));
backup.restore(archiveIn, freshStore);                                       // now decodable
```

The [`KeyDisasterRecoveryDrillTest`](../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/example/KeyDisasterRecoveryDrillTest.java)
drills this end to end: an encrypted store is backed up to a ciphertext archive; with the keyring lost the
archive **cannot** be restored (`CipherException`) and `verify` reports the missing key; after escrow
recovery the archive verifies clean and restores into a fresh store that reads the history again. **Restore
a tenant's data *and* its keys — proven.**

> **Guardrail (crypto-shred interplay).** For deletion to be real, a shredded tenant key must be gone from
> escrow too — otherwise the tenant is recoverable and not deleted. Tenant-delete (`PROD-10`) destroys the
> escrow deposits alongside the operational key.

## Integrity verification

Two non-destructive checks, sharing one rule set (exactly one root, every `previous()`/`mergedFrom()` link
resolves, unique sequences, branch heads exist):

- **A backup archive** — `StoreBackup.verify(in)` decodes every version (proving the bytes are well-formed
  and, for an encrypting codec, that the **keys are present**) and checks each chain. A missing key or
  corrupt block is reported as a problem, not thrown — one bad project never hides the rest.
- **A live store** — `IntegrityVerifier(store).verify()` scans every project's chain and branch heads. Run
  it after a restore, and on a schedule, to catch silent corruption.

```java
IntegrityVerifier.Report report = new StoreBackup(codec).verify(archiveIn);
if (!report.ok()) { report.problems().forEach(p -> log.error("integrity: {} — {}", p.projectId(), p.detail())); }
```

## Recovery objectives per SPOF

The [CFIA](resilience.md#component-failure-impact-analysis-cfia) names the single points of failure; each one
needs a *number*, not just a countermeasure. The targets below are per-SPOF **RTO** (time to restore the
service) and **RPO** (tolerable data loss), and each is the thing its named [game-day](chaos-and-replicas.md#game-day-catalog)
**measures** — a target, not a guarantee, until a drill has met it.

| SPOF | Recovery action | RTO target | RPO target | Validated by |
| --- | --- | --- | --- | --- |
| Shared JDBC datastore — **primary loss** | Promote the streaming replica | **≤ 5 min** | **≈ 0** (last durably-committed version) | GD-DS-FAILOVER |
| Shared JDBC datastore — **plane loss** | Restore the latest archive into a fresh store | **≤ 60 min** | **≤ 1 h** (continuous archiving; nightly full ⇒ 24 h) | GD-RESTORE / GD-PAIR-NOFAILOVER |
| HSM / key service | HA HSM failover; ride on cached data keys | **≤ 5 min** (and < key-cache TTL) | **0** — keys escrowed, every generation | GD-HSM-OUT |
| Key custodian | Assemble the M-of-N quorum, run the ceremony | **≤ 4 h** | **0** (escrow) | GD-KEY-CEREMONY / GD-PAIR-HSM-CUSTODY |
| Server node | LB drain + retry on a replica | **≤ 30 s** | **0** — stateless, state lives in the store | GD-NODE-KILL |
| Load balancer / ingress | Health-checked LB / DNS failover | **≤ 60 s** | **0** | GD-LB-FAILOVER |
| Commit coordinator (per-project) | Lock timeout + watchdog breaks the abandoned lock | **≤ 30 s** (that project) | **0** — a failed commit never moved the head | GD-COORD-WEDGE |
| `JdbcSessionStore` | Graceful re-auth | **≤ 5 min** | **n/a** — sessions are operational state, rebuilt by re-login | GD-SESS-FLUSH |
| Blob store | Restore / re-attach the replicated backend | **≤ 60 min** | **≤ blob backup cadence** | GD-BLOB-OUT |
| External IdP | Existing sessions ride it out; restore IdP for new logins | **0** existing · **≤ 5 min** new logins | **0** — no history involved | GD-IDP-OUT / GD-PAIR-IDP-SESS |

Two patterns fall out of the append-only design. **Control-plane** recoveries — node, load balancer,
coordinator, session, IdP — are seconds-to-minutes at **RPO 0**, because those components carry no history to
lose. The **data-plane** SPOFs — the datastore and blobs — are the only ones with a real RPO, and even there
the append-only log keeps it small: incremental/continuous archiving lets the datastore RPO approach the last
committed version, and the keys carry **RPO 0** because escrow captures every generation. The datastore's two
rows are exactly the [pairwise](resilience.md#pairwise-pass--where-two-failures-compound) case: the ≤ 5 min
number holds *only while the replica is healthy* — lose the failover path too (GD-PAIR-NOFAILOVER) and the
objective falls back to the ≤ 60 min restore.

## Test the runbook, not just the code

A restore path that has never been rehearsed is a guess. Treat `KeyDisasterRecoveryDrillTest` as the CI
proof of the *mechanism*, and schedule a periodic **operational** drill: restore last night's archive into a
scratch store, recover keys from escrow, run `IntegrityVerifier`, check out a known project, and record the
measured RTO against the target in the table above.
