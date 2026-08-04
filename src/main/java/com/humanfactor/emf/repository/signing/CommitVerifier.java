package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme.HybridPublicKey;

/**
 * Verifies a {@link SignedCommit} against the author's registered key (spec §14.5): the gate a server puts in
 * front of the commit path so only attributable, untampered commits are accepted. It recomputes the commit's
 * canonical bytes and checks the signature under the {@link SigningTrustStore}'s key for the claimed author —
 * so tampering with the operations, replaying the signature onto a different base/branch/project, an unknown
 * author, or an impostor signing under the wrong key all fail.
 */
public final class CommitVerifier {

    /** The outcome of verifying a signed commit. */
    public enum CommitTrust {
        /** Author is registered and the signature is valid over the commit's canonical bytes. */
        TRUSTED,
        /** The claimed author has no registered key. */
        UNKNOWN_AUTHOR,
        /** The signature does not validate (tampered, replayed, or made with the wrong key). */
        BAD_SIGNATURE,
    }

    private final PostQuantumSignatureScheme scheme;
    private final SigningTrustStore trust;

    public CommitVerifier(PostQuantumSignatureScheme scheme, SigningTrustStore trust) {
        this.scheme = scheme;
        this.trust = trust;
    }

    public CommitTrust verify(SignedCommit commit) {
        HybridPublicKey key = trust.keyFor(commit.author());
        if (key == null) {
            return CommitTrust.UNKNOWN_AUTHOR;
        }
        byte[] canonical = CanonicalCommit.bytes(commit.projectId(), commit.branch(), commit.base(), commit.change());
        return scheme.verify(key, canonical, commit.signature()) ? CommitTrust.TRUSTED : CommitTrust.BAD_SIGNATURE;
    }

    /** Whether {@code commit} is trusted (registered author + valid signature). */
    public boolean isTrusted(SignedCommit commit) {
        return verify(commit) == CommitTrust.TRUSTED;
    }
}
