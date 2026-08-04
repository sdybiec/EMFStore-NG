package com.humanfactor.emf.repository.crypto;

import java.time.Clock;

/**
 * A {@link PayloadCipher} that writes a {@link KeyUsageEvent} for every seal and open (spec §14.5): the
 * successful use of a tenant's key, and — crucially — every <em>refused</em> use (a wrong key or a
 * tampered blob raising {@link CipherException}), which is recorded before the exception propagates. It
 * decorates any delegate cipher, so key-usage auditing composes over an in-memory, HSM, or
 * escrow-recovered keyring alike without disturbing the encryption itself.
 */
public final class AuditingPayloadCipher implements PayloadCipher {

    private final PayloadCipher delegate;
    private final String tenant;
    private final KeyUsageLog log;
    private final Clock clock;

    public AuditingPayloadCipher(PayloadCipher delegate, String tenant, KeyUsageLog log, Clock clock) {
        this.delegate = delegate;
        this.tenant = tenant;
        this.log = log;
        this.clock = clock;
    }

    @Override
    public byte[] seal(byte[] plaintext) {
        return audited("seal", () -> delegate.seal(plaintext), plaintext.length);
    }

    @Override
    public byte[] open(byte[] sealed) {
        return audited("open", () -> delegate.open(sealed), sealed.length);
    }

    private byte[] audited(String operation, java.util.function.Supplier<byte[]> op, int bytes) {
        try {
            byte[] result = op.get();
            log.record(new KeyUsageEvent(tenant, operation, "ok", clock.millis(), bytes + " bytes"));
            return result;
        } catch (RuntimeException failure) {
            log.record(new KeyUsageEvent(tenant, operation, "denied", clock.millis(),
                    failure.getClass().getSimpleName()));
            throw failure;
        }
    }
}
