package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.signing.CommitVerifier.CommitTrust;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The audit result for a single commit in a history (spec §14.5): the version it produced, its author, the
 * signature {@link CommitTrust trust}, and whether it <em>chained</em> to its recorded predecessor. A commit
 * is {@link #ok()} only if it is both trusted and correctly chained — so a valid signature on a commit spliced
 * into the wrong place in history is still flagged.
 */
public record CommitAudit(VersionId produced, String author, CommitTrust trust, boolean chained) {

    /** Whether this commit is both trusted (registered author + valid signature) and correctly chained. */
    public boolean ok() {
        return trust == CommitTrust.TRUSTED && chained;
    }
}
