package com.humanfactor.emf.repository.server.crypto;

import com.humanfactor.emf.repository.crypto.CipherException;

/**
 * Thrown when a shredded tenant's key is asked for (production-readiness PROD-10). It extends
 * {@link CipherException} so the encryption-at-rest path treats it exactly like any other "no key" failure —
 * a shredded tenant's history is unreadable, and that is the intended, permanent outcome rather than an error
 * to recover from.
 *
 * <p>The distinct type exists so an operator reading a stack trace can tell "this tenant was deliberately
 * destroyed" apart from "this tenant was never provisioned", which are the same symptom and very different
 * situations.
 */
public final class ShreddedTenantException extends CipherException {
    private static final long serialVersionUID = 1L;

    public ShreddedTenantException(String tenant) {
        super("tenant '" + tenant + "' has been crypto-shredded; its key cannot be derived and its "
                + "encrypted history is permanently unreadable", null);
    }
}
