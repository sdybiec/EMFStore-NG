package com.humanfactor.emf.repository.admin.tenant;

import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.AuditLog;
import com.humanfactor.emf.repository.crypto.EscrowVault;
import com.humanfactor.emf.repository.crypto.TenantKeyring;
import com.humanfactor.emf.repository.governance.LegalHoldRegistry;
import com.humanfactor.emf.repository.api.admin.TenantStatus;

/**
 * First-class tenant lifecycle (production-readiness PROD-10): provision, suspend/resume, and <b>delete via
 * audited crypto-shred</b>. Delete is the interesting one — Vellum's history is append-only, so it cannot be
 * mutated to erase a tenant. Instead, destroying the tenant's keys (every generation) <i>and</i> its escrow
 * copies renders the tenant's encrypted-at-rest history permanently unreadable: irreversible deletion without
 * touching the log (deep-dive B). This turns the append-only-vs-erasure tension into an advantage.
 *
 * <p>Guardrails on delete: an explicit irreversibility confirmation, and a legal-hold window that refuses
 * deletion while set. Every transition is audited.
 *
 * <p><b>Caveat:</b> crypto-shred only works for data sealed under a tenant key. Unencrypted or shared-key
 * projects have no crypto-shred path and need a different erasure story (physical purge) — out of scope here.
 *
 * <h2>Where the status lives</h2>
 * In a {@link TenantStatusStore}, not in a field here. The two halves of this lifecycle used to have different
 * durability: the shred survived a restart because the salt tombstone did, while ACTIVE/SUSPENDED sat in an
 * in-heap map — so a suspension lapsed the next time the node bounced and was invisible to every other node in
 * a fleet. Suspend is a containment action, and the dramatic half being correct is what kept the quiet half's
 * gap out of sight. Constructors that do not name a store still get {@link InMemoryTenantStatusStore}, which is
 * the right thing for a single-process test and exactly what the server must not use.
 */
public final class TenantLifecycle {

    /** Seeds a newly provisioned tenant — create its key, quota, and ACL. Runs inside {@link #provision}. */
    @FunctionalInterface
    public interface Provisioning {
        void seed(String tenant);
    }

    private final TenantKeyring keyring;
    private final EscrowVault escrow; // nullable — no escrow to shred
    private final AuditLog audit;

    private final TenantStatusStore status;
    private final LegalHoldRegistry legalHold;

    public TenantLifecycle(TenantKeyring keyring, EscrowVault escrow, AuditLog audit) {
        this(keyring, escrow, audit, new LegalHoldRegistry());
    }

    /**
     * Uses a <b>shared</b> {@link LegalHoldRegistry} (production-readiness PROD-16) so a legal hold placed here
     * also blocks history retention and audit purge — one hold, honored everywhere.
     */
    public TenantLifecycle(TenantKeyring keyring, EscrowVault escrow, AuditLog audit, LegalHoldRegistry legalHold) {
        this(keyring, escrow, audit, legalHold, new InMemoryTenantStatusStore());
    }

    /**
     * Keeps tenant status in {@code status} — pass a {@link JdbcTenantStatusStore} for a server, where a
     * suspension has to outlive the process and be seen by every node.
     */
    public TenantLifecycle(TenantKeyring keyring, EscrowVault escrow, AuditLog audit, LegalHoldRegistry legalHold,
                           TenantStatusStore status) {
        this.keyring = keyring;
        this.escrow = escrow;
        this.audit = audit;
        this.legalHold = legalHold;
        this.status = status;
    }

    /**
     * Provisions a new tenant: runs {@code seed} to create its key / quota / ACL, then marks it
     * {@link TenantStatus#ACTIVE}. Fails if the tenant already exists.
     */
    public void provision(String tenant, Provisioning seed) {
        if (status.putIfAbsent(tenant, TenantStatus.ACTIVE) != null) { // durable, so a re-provision after a
            // restart is still refused -- and two nodes racing converge on one winner rather than both seeding
            throw new IllegalStateException("tenant already provisioned: " + tenant);
        }
        if (seed != null) {
            seed.seed(tenant);
        }
        audit.record(new AuditEvent("tenant-admin", 0L, "tenant-provision", tenant, "status=ACTIVE"));
    }

    /** Suspends a tenant: blocks writes, keeps data. Reversible via {@link #resume}. */
    public void suspend(String tenant) {
        transition(tenant, TenantStatus.SUSPENDED, "tenant-suspend");
    }

    /** Resumes a suspended tenant back to {@link TenantStatus#ACTIVE}. */
    public void resume(String tenant) {
        requireExists(tenant);
        if (status.status(tenant) == TenantStatus.DELETED) {
            throw new IllegalStateException("tenant is deleted and cannot be resumed: " + tenant);
        }
        transition(tenant, TenantStatus.ACTIVE, "tenant-resume");
    }

    public TenantStatus status(String tenant) {
        return status.status(tenant);
    }

    /**
     * Records {@code tenant} as {@link TenantStatus#DELETED} for a shred that <b>already happened elsewhere</b> —
     * a disaster-recovery restore whose archive carries a salt tombstone. No key is destroyed here, because
     * there is nothing left to destroy; this only stops the recovered node contradicting its own archive.
     *
     * <p>It exists because a recovery node boots <em>before</em> the restore runs, and boot provisions every
     * tenant named in {@code vellum.tenants} as ACTIVE. Without this the restore would leave a crypto-shredded
     * tenant looking live over history whose key can no longer be derived — an operator reading the admin
     * surface would see a healthy tenant, and every read of it would fail deep in the cipher. Same resurrection
     * the salt tombstone prevents at boot, reached through the restore path instead.
     */
    public void adoptShredded(String tenant) {
        if (status.status(tenant) == TenantStatus.DELETED) {
            return; // idempotent: a second restore of the same archive says nothing new
        }
        status.put(tenant, TenantStatus.DELETED);
        audit.record(new AuditEvent("tenant-admin", 0L, "tenant-delete-adopted", tenant,
                "restored archive carries a crypto-shred tombstone; recorded DELETED without re-shredding"));
    }

    /** Guard for the write path: throws unless the tenant is {@link TenantStatus#ACTIVE}. */
    public void requireWritable(String tenant) {
        TenantStatus s = status.status(tenant);
        if (s != TenantStatus.ACTIVE) {
            throw new TenantNotWritableException(tenant, s == null ? TenantStatus.DELETED : s);
        }
    }

    /** Places a legal hold that refuses deletion (and retention) until released. */
    public void placeLegalHold(String tenant) {
        requireExists(tenant);
        legalHold.place(tenant);
        audit.record(new AuditEvent("tenant-admin", 0L, "legal-hold-place", tenant, ""));
    }

    public void releaseLegalHold(String tenant) {
        legalHold.release(tenant);
        audit.record(new AuditEvent("tenant-admin", 0L, "legal-hold-release", tenant, ""));
    }

    public boolean underLegalHold(String tenant) {
        return legalHold.isHeld(tenant);
    }

    /**
     * <b>Deletes a tenant by crypto-shred</b>: destroys every key generation and its escrow copies, so the
     * tenant's encrypted history is permanently unreadable — without mutating the append-only log. Audited and
     * irreversible.
     *
     * <p>Refuses if the tenant is under legal hold, or if {@code confirmation} does not equal the tenant id —
     * a deliberate acknowledgement that this cannot be undone.
     *
     * @throws IllegalStateException    if the tenant is under legal hold
     * @throws IllegalArgumentException if {@code confirmation} does not match the tenant id
     */
    public void delete(String tenant, String confirmation) {
        requireExists(tenant);
        if (status.status(tenant) == TenantStatus.DELETED) {
            return; // idempotent — already shredded
        }
        if (legalHold.isHeld(tenant)) {
            throw new IllegalStateException("tenant '" + tenant + "' is under legal hold; release it first");
        }
        if (!tenant.equals(confirmation)) {
            throw new IllegalArgumentException(
                    "delete is irreversible; confirmation must equal the tenant id");
        }
        keyring.shred(tenant);          // destroy every key generation → ciphertext inert
        if (escrow != null) {
            escrow.destroy(tenant);     // destroy escrow copies → no recovery path remains
        }
        status.put(tenant, TenantStatus.DELETED);
        audit.record(new AuditEvent("tenant-admin", 0L, "tenant-delete", tenant,
                "crypto-shred: keys + escrow destroyed; encrypted history permanently unreadable; irreversible"));
    }

    // ---- internals -------------------------------------------------------------

    private void transition(String tenant, TenantStatus to, String action) {
        requireExists(tenant);
        status.put(tenant, to);
        audit.record(new AuditEvent("tenant-admin", 0L, action, tenant, "status=" + to));
    }

    private void requireExists(String tenant) {
        if (status.status(tenant) == null) {
            throw new IllegalArgumentException("no such tenant: " + tenant);
        }
    }
}
