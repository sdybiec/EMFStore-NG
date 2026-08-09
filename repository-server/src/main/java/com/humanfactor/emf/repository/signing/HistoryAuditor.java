package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.signing.CommitVerifier.CommitTrust;
import com.humanfactor.emf.repository.signing.SignedCommitLog.Entry;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.List;

/**
 * Audits a project's whole signed history (spec §14.5): it verifies every commit's signature against the trust
 * store <em>and</em> checks that the chain is unbroken — each commit's base links to the version its
 * predecessor produced (the first to the root). So beyond single-commit tampering, it detects a commit
 * inserted, removed, or reordered in the history: a valid signature in the wrong place still fails the chain
 * check. The result is an ordered {@link AuditReport} attesting the history — or pinpointing where it breaks.
 */
public final class HistoryAuditor {

    private final CommitVerifier verifier;

    public HistoryAuditor(CommitVerifier verifier) {
        this.verifier = verifier;
    }

    /** Audits the signed {@code log} of a history rooted at {@code root} (the shared/base version). */
    public AuditReport audit(VersionId root, SignedCommitLog log) {
        List<CommitAudit> audits = new ArrayList<>();
        VersionId expectedBase = root;
        for (Entry entry : log.entries()) {
            CommitTrust trust = verifier.verify(entry.commit());
            boolean chained = entry.commit().base().equals(expectedBase);
            audits.add(new CommitAudit(entry.produced(), entry.commit().author(), trust, chained));
            expectedBase = entry.produced();
        }
        return new AuditReport(audits);
    }
}
