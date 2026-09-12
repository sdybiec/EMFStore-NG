package com.humanfactor.emf.repository.drift;

import com.humanfactor.emf.repository.version.VersionId;

/**
 * What a history-chain check found: the two sides folded different operation sequences to reach the same version.
 *
 * <h2>This is not a drift report, and the distinction is the reason it is a separate type</h2>
 * {@link DriftReport} says <em>your model is not the server's model</em>. This says <em>your history is not the
 * server's history</em> — the operations you applied to get here are not the ones that were committed, in the
 * order they were committed. The remedies differ accordingly: a state divergence is repaired by rebuilding the
 * base from the server, while a history divergence means the span a client received and applied was not the span
 * the server sent, which is a transport or replay problem and not something re-checking out will explain.
 *
 * <p>Folding them into one report type would have been convenient and would have lost exactly the information
 * that makes D worth having alongside B and C: <b>which of the two questions failed.</b> A single "they
 * disagree" is the answer neither mechanism is for.
 *
 * <p>What it cannot tell you is <em>where</em> in the history the sequences parted. A chain is a fold, so a
 * mismatch at the head says only that some operation before it differed; the version it names is where the
 * disagreement was <em>observed</em>, not where it began. Narrowing that is a bisection over
 * {@code historyChain} at earlier versions — which is exactly the query the endpoint method supports, and the
 * reason it takes an arbitrary version rather than only the head.
 *
 * @param projectId the project whose history was checked
 * @param version   the version both sides claim to be at — where the disagreement surfaced, not where it started
 * @param expected  the chain the server reports at that version
 * @param actual    the chain the client folded from the operations it received and applied
 */
public record HistoryChainMismatch(String projectId, VersionId version, String expected, String actual) {

    /** A one-line summary naming both chains — short enough for a log line that will be read. */
    @Override
    public String toString() {
        return "history-chain mismatch in " + projectId + " at "
                + (version == null ? "(no version)" : version.value())
                + ": server " + expected + ", local " + actual;
    }

    /** The summary plus what it does and does not imply — the text worth putting in an alert. */
    public String detail() {
        return this + "\n  The operations this client applied are not the ones the server committed, in the order "
                + "it committed them — a dropped or reordered version in transit.\n"
                + "  This says nothing about whether the two models agree: a state check (ProjectDigest) is a "
                + "separate question, and a history mismatch can leave the states identical or not.\n"
                + "  To narrow where the sequences parted, compare historyChain at earlier versions; this "
                + "version is where the disagreement surfaced, not where it began.";
    }
}
