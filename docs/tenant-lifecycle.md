# Tenant lifecycle

Vellum manages tenants first-class (production-readiness PROD-10): **provision**, **suspend/resume**, and
**delete via audited crypto-shred**. Delete is the interesting one, and it turns a usual event-sourcing
weakness into a strength.

## The append-only-vs-erasure tension, resolved

Vellum's history is append-only — you cannot mutate the log to erase a tenant's data, which normally makes
right-to-erasure and tenant-delete hard for event-sourced systems. Vellum's escape hatch is
**crypto-shredding**: because `EncryptingVersionCodec` seals every version with the tenant's key from the
`TenantKeyring`, **destroying that tenant's keys renders its entire encrypted history permanently
unreadable** — effective, irreversible deletion **without touching the append-only log**.

[`TenantLifecycle.delete`](../repository-server/src/main/java/com/humanfactor/emf/repository/admin/tenant/TenantLifecycle.java) makes
this first-class:

```java
TenantLifecycle lifecycle = new TenantLifecycle(keyring, escrowVault, auditLog);
lifecycle.delete("acme", "acme");   // confirmation must equal the tenant id
```

It does two things and audits them:

1. `keyring.shred("acme")` — destroys **every key generation** for the tenant, so `cipherFor` throws and the
   ciphertext at rest is inert.
2. `escrowVault.destroy("acme")` — destroys the **escrow copies** too. This is the guardrail that makes it
   *real* deletion: an escrowed key is a recovery path, so leaving it would mean the tenant is recoverable
   and therefore not deleted.

`TenantLifecycleTest` proves the whole chain: write encrypted history → delete → the history can no longer be
read (`CipherException`) **and** escrow recovery has nothing to rebuild from. Data gone, recovery gone,
log untouched.

## Guardrails on delete

- **Irreversibility confirmation** — `delete(tenant, confirmation)` refuses unless `confirmation` equals the
  tenant id, a deliberate acknowledgement that this cannot be undone.
- **Legal hold** — `placeLegalHold(tenant)` refuses deletion until `releaseLegalHold(tenant)`; the retention
  window for litigation or compliance.
- **Idempotent** — deleting an already-deleted tenant is a no-op.

## Provision & suspend

```java
lifecycle.provision("acme", tenant -> {
    keyring.withTenant(tenant);   // create the data key (escrow-armed keyring escrows it automatically)
    quota.seed(tenant);           // seed the tenant quota
    acl.seed(tenant);             // seed the ACL
});

lifecycle.suspend("acme");   // block writes, KEEP data (reversible — e.g. non-payment)
lifecycle.resume("acme");    // back to ACTIVE
```

`provision` runs a caller-supplied seed so key/quota/ACL creation stays decoupled from the lifecycle service.
`suspend` is a **reversible** hold — data is kept, only writes are blocked — distinct from the irreversible
`delete`.

### Enforcing suspension

Wire the write-path guard into the commit path so a suspended tenant is genuinely read-only:

```java
lifecycle.requireWritable(tenantOf(projectId)); // throws TenantNotWritableException if not ACTIVE
```

## Running delete as a campaign

The key/escrow shred is atomic. Any follow-on work — purging the tenant's now-inert archives across many
projects, updating projections — runs as a [campaign](campaigns.md) (PROD-11) so it is resumable and fully
audited across the fleet:

```java
new CampaignRunner(jobStore, auditLog, nodeId)
        .run("delete-acme", tenantProjectIds, projectId -> archives.purge(projectId));
```

## Caveat — what crypto-shred cannot delete

Crypto-shred only works for data **sealed under a tenant key**. A project stored unencrypted, or under a
shared key, has no crypto-shred path — deleting it needs a different erasure story (a physical purge of the
version rows), which is out of scope for this mechanism. Encrypt-at-rest per tenant is the prerequisite for
compliant, log-preserving tenant deletion.
