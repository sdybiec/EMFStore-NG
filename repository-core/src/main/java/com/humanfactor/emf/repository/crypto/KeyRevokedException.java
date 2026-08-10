package com.humanfactor.emf.repository.crypto;

/**
 * Thrown when a payload is sealed under a key generation that has been <em>revoked</em> as compromised
 * (spec §14.5). Unlike a merely retired generation (whose key is simply gone), a revoked generation's
 * key may still be present — the keyring refuses it anyway, failing closed: a compromised key must not
 * decrypt data even one more time. A {@link CipherException}, so existing catch sites still handle it,
 * with the specific type for callers that distinguish revocation from other cipher failures.
 */
public final class KeyRevokedException extends CipherException {
    private static final long serialVersionUID = 1L;

    public KeyRevokedException(String message) {
        super(message, null);
    }
}
