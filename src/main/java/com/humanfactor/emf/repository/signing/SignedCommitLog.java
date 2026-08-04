package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An append-only ledger pairing each {@link SignedCommit} with the version it produced (spec §14.5): the
 * signed audit trail a {@link HistoryAuditor} walks to attest a project's whole history. Recording the
 * produced version alongside the commit is what lets the auditor check the <em>chain</em> — that each commit's
 * base links to its predecessor — not just each signature in isolation.
 */
public final class SignedCommitLog {

    /** One ledger entry: the {@code produced} version and the {@link SignedCommit} that created it. */
    public record Entry(VersionId produced, SignedCommit commit) implements java.io.Serializable {
    }

    private final List<Entry> entries = Collections.synchronizedList(new ArrayList<>());

    /** Appends the commit that produced {@code produced}; returns {@code this} for chaining. */
    public SignedCommitLog record(VersionId produced, SignedCommit commit) {
        entries.add(new Entry(produced, commit));
        return this;
    }

    /** The recorded entries, in commit order. */
    public List<Entry> entries() {
        synchronized (entries) {
            return List.copyOf(entries);
        }
    }
}
