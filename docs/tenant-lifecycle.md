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

`TenantLifecycleTest` proves the chain against an injected keyring; `CryptoShredTest` proves it against a booted
server — share a project owned by a tenant, commit, delete the tenant, and the history is unreadable while the
rows sit untouched in the `versions` table.

## Turning it on

```
vellum.keyring.master     = <secret>     # prefer VELLUM_SECRET_VELLUM_KEYRING_MASTER
vellum.encryption.at-rest = true         # seal every version with its project's tenant key
vellum.tenants            = acme,euCo    # provisioned ACTIVE at boot
vellum.governance.project-tenants = acmeDocs=acme,euCoDocs=euCo
```

Then `suspend` / `resume` / `hold` / `release` / `delete` over the admin surface or the console. **Switch
encryption on at provisioning time, not on a populated store**: enabling it over existing plaintext makes that
plaintext unreadable, and disabling it over ciphertext does the same.

### Where the keys live, and why it matters

Keys are **derived**, not stored: `HKDF(master, salt, tenant)`, where the salt is a per-tenant random value in
the `tenant_key_salts` table. Both halves are load-bearing, and the design is the way it is because either one
alone fails:

- **keys in memory** — which is what every `TenantKeyring` in this repository did before
  [`DerivedTenantKeyring`](../repository-server/src/main/java/com/humanfactor/emf/repository/server/crypto/DerivedTenantKeyring.java)
  — means a restart erases every tenant, so encryption at rest over a durable store is a data-loss feature, and
  a shred lasts only until the next boot;
- **keys derived from the master alone** would be durable and would make the shred a fiction: whoever holds the
  master could reconstruct what was supposedly destroyed.

Destroying the salt is therefore the erasure. The row is not deleted — it is tombstoned, so a tenant listed
again in `vellum.tenants` after a delete is **not** re-provisioned, and cannot come back as a live, empty tenant
sitting on history nothing can open.

**Escrow is not wired**, and for this keyring it is inapplicable rather than missing: a derived key has no
wrapped copy to deposit, so there is none to destroy. The recovery inputs are the master secret and the salt,
and escrowing a copy of a derived key would re-introduce exactly the recovery path a shred removes. Point 2
above describes the `InMemoryTenantKeyring` path, which the shipped server does not use.

**There is no key rotation**, so one generation per tenant. Rotating a derived key means versioning the salt and
re-encoding history; a deployment needing it supplies its own `TenantKeyring` over a KMS.

## Guardrails on delete

- **Irreversibility confirmation** — `delete(tenant, confirmation)` refuses unless `confirmation` equals the
  tenant id, a deliberate acknowledgement that this cannot be undone.
- **Legal hold** — `placeLegalHold(tenant)` refuses deletion until `releaseLegalHold(tenant)`; the retention
  window for litigation or compliance. The launcher shares one `LegalHoldRegistry` with history retention and
  the WORM audit chain, so a hold placed here stops all three.
- **Suspend blocks writes and still serves reads** — the `requireWritable` guard sits on the secured service's
  single write gate. A suspended tenant's projects refuse commits with `TenantNotWritableException`; reads keep
  working, because suspend is "block writes, keep data" rather than a blackout. A *deleted* tenant needs no read
  gate: its history is ciphertext under a key that no longer exists, so the read fails at the layer that
  actually enforces the erasure.

- **Idempotent** — deleting an already-deleted tenant is a no-op.

**Status is durable and fleet-shared.** ACTIVE/SUSPENDED/DELETED is a row in `tenant_status` (schema `V6`) on
any node with a datasource, read through the `TenantStatusStore` seam; a node with no datasource gets the
in-heap `InMemoryTenantStatusStore`, which is right for a single-process embedding and wrong for a server.

It used to be a map field on `TenantLifecycle`, which gave the two halves of this lifecycle different
durability. The shred survived a restart because its salt tombstone did; a suspension did not, and was
invisible to every other node besides. **Suspend is a containment action** — a billing stop, a compromised
credential, a regulator's instruction — so one that lapses on the next deploy and applies to one node of
several is not containment. Nothing caught it because every test suspended and asserted within one process, a
topology in which the map *is* the whole fleet and never restarts.

One consequence to expect: a shredded tenant now reports `DELETED` after a restart rather than being absent.
Both were once true, since the DELETED was simply forgotten; "no such tenant" and "that tenant is destroyed"
are different answers, and only the second one is correct.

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
