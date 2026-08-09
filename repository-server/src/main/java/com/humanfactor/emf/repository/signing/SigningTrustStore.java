package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme.HybridPublicKey;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The registry of author signing keys a {@link CommitVerifier} trusts (spec §14.5): a commit is only
 * attributable to an author whose public key is registered here, so a signature made with any other key — even
 * one claiming that author's name — is untrusted. The stand-in for a key-directory / PKI the deployment
 * maintains.
 */
public final class SigningTrustStore {

    private final Map<String, HybridPublicKey> keys = new ConcurrentHashMap<>();

    /** Registers {@code author}'s public key; returns {@code this} for chaining. */
    public SigningTrustStore register(String author, HybridPublicKey key) {
        keys.put(author, key);
        return this;
    }

    /** The registered public key for {@code author}, or {@code null} if the author is unknown. */
    public HybridPublicKey keyFor(String author) {
        return keys.get(author);
    }
}
