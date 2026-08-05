package com.humanfactor.emf.repository.crypto;

import java.time.Clock;

/**
 * A {@link TenantKeyring} that audits every key use (spec §14.5, §13.5): it wraps any delegate keyring
 * and returns {@link AuditingPayloadCipher}s, so each seal/open a tenant's key performs — success or
 * refusal — is written to a {@link KeyUsageLog}. Drops into the {@code EncryptingVersionCodec} seam
 * transparently, so the repository gains a key-usage audit trail without any change above storage.
 */
public final class AuditingTenantKeyring implements TenantKeyring {

    private final TenantKeyring delegate;
    private final KeyUsageLog log;
    private final Clock clock;

    public AuditingTenantKeyring(TenantKeyring delegate, KeyUsageLog log, Clock clock) {
        this.delegate = delegate;
        this.log = log;
        this.clock = clock;
    }

    /** Audits with a system-UTC clock. */
    public AuditingTenantKeyring(TenantKeyring delegate, KeyUsageLog log) {
        this(delegate, log, Clock.systemUTC());
    }

    @Override
    public PayloadCipher cipherFor(String tenant) {
        return new AuditingPayloadCipher(delegate.cipherFor(tenant), tenant, log, clock);
    }

    @Override
    public void shred(String tenant) {
        delegate.shred(tenant); // crypto-shred passes through the audit decorator to the real keyring
    }
}
