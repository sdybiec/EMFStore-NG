package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * A commit carrying a signature over its canonical bytes (spec §14.5): the claimed {@code author}, the commit
 * itself (project, branch, base version and change package), and the {@code signature} a {@link CommitVerifier}
 * checks against the author's registered public key. The author is only a <em>claim</em> until verified — the
 * signature must validate under the key the trust store holds for that author.
 */
public record SignedCommit(String author, String projectId, String branch, VersionId base,
                           ChangePackage change, byte[] signature) implements java.io.Serializable {
}
