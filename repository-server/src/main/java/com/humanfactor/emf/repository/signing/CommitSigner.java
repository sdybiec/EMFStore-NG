package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme;
import com.humanfactor.emf.repository.crypto.PostQuantumSignatureScheme.HybridKeyPair;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * Signs a commit for its author (spec §14.5): it canonicalizes the commit (change package + project/branch/base
 * context) and signs those bytes with the author's key pair, producing a {@link SignedCommit} a
 * {@link CommitVerifier} can check. Uses the same {@link PostQuantumSignatureScheme} as the verifier, so the
 * signed-commit workflow is post-quantum by construction.
 */
public final class CommitSigner {

    private final PostQuantumSignatureScheme scheme;

    public CommitSigner(PostQuantumSignatureScheme scheme) {
        this.scheme = scheme;
    }

    public SignedCommit sign(String author, String projectId, String branch, VersionId base,
                             ChangePackage change, HybridKeyPair authorKey) {
        byte[] signature = scheme.sign(authorKey, CanonicalCommit.bytes(projectId, branch, base, change));
        return new SignedCommit(author, projectId, branch, base, change, signature);
    }
}
