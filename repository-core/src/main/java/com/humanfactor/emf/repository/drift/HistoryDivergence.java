package com.humanfactor.emf.repository.drift;

import com.humanfactor.emf.repository.version.VersionId;

/**
 * Where a client's history first stopped agreeing with the server's — the narrowed answer to a
 * {@link HistoryChainMismatch}.
 *
 * <h2>It names a span, not a commit, and that is a property of the wire rather than of the search</h2>
 * A client folds forward only to the heads it actually lands on. An update spanning v10&nbsp;→&nbsp;v15 gives it
 * chain values for <b>v10 and v15</b> and nothing between, because {@code UpdateSpan.operations()} is a flat list
 * with no version boundaries inside it — the client cannot compute a per-version chain within a span even in
 * principle, which is the same constraint that made the fold per-operation in the first place.
 *
 * <p>So {@link #lastAgreed()} and {@link #firstDisagreed()} are consecutive versions <em>in the client's own
 * record</em>, and the divergence entered somewhere in the update that carried it between them. That is still the
 * difference between "somewhere in your history" and "during the update that took you from v10 to v15" — but it
 * is not per-commit precision, and calling the operation a bisection should not imply that it is.
 *
 * <p>{@code lastAgreed} is null when the divergence predates everything the client still has a record of, which
 * is a real answer and a different one: it means the window was too small to contain the cause, not that the
 * cause is at the beginning of history.
 *
 * @param projectId      the project searched
 * @param lastAgreed     the newest version whose chain both sides agree on, or null if none in the record does
 * @param firstDisagreed the oldest version in the record whose chain disagrees
 * @param serverChain    the server's chain at {@code firstDisagreed}
 * @param clientChain    the chain the client folded to at {@code firstDisagreed}
 * @param roundTrips     how many server calls the search cost — recorded so the log(n) claim is observable
 */
public record HistoryDivergence(String projectId, VersionId lastAgreed, VersionId firstDisagreed,
                                String serverChain, String clientChain, int roundTrips) {

    /** Whether the record contained an agreeing version to bound the span from below. */
    public boolean isBounded() {
        return lastAgreed != null;
    }

    @Override
    public String toString() {
        return "history diverged in " + projectId + " between "
                + (lastAgreed == null ? "(before the recorded window)" : lastAgreed.value())
                + " and " + firstDisagreed.value() + " (" + roundTrips + " round trip(s))";
    }

    /** The summary plus what it does and does not narrow to. */
    public String detail() {
        StringBuilder b = new StringBuilder(toString()).append('\n');
        b.append("  server ").append(serverChain).append("\n  local  ").append(clientChain).append('\n');
        if (isBounded()) {
            b.append("  The operations that carried this client from ").append(lastAgreed.value())
                    .append(" to ").append(firstDisagreed.value())
                    .append(" are not the ones the server committed between those versions.\n")
                    .append("  It cannot be narrowed further from here: a span arrives as a flat operation list, "
                            + "so the client has no per-version chain inside it.\n");
        } else {
            b.append("  No version in the client's record agrees, so the divergence predates the window rather "
                    + "than beginning at the version named. Widen the record, or re-check out.\n");
        }
        b.append("  This says nothing about whether the two models agree — that is a state question "
                + "(ProjectDigest), and a history divergence can leave the states identical or not.");
        return b.toString();
    }
}
