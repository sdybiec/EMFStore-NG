package com.humanfactor.emf.repository.client.progress;

import java.util.Objects;

/**
 * The user stopped a long operation at a {@link SafePoint}. Not a failure, and the distinction is not cosmetic.
 *
 * <h2>Why a distinct type and not a boolean return</h2>
 * The alternative was for a producer to return normally and let the caller notice. Both retry loops show what
 * that costs: they already have a "stop early" return — {@code Budget.pause} returning false on an interrupt —
 * and every caller of it {@code break}s out of the loop into {@code recordRetriesExhausted} and
 * {@code SyncNotConvergedException}. A deliberate stop taking that path would be reported to the user as a sync
 * that did not converge and counted in {@code ClientMetrics} as a retry exhaustion. The condition has to be
 * unlaunderable, so it is a throw with a type of its own.
 *
 * <p>The same argument holds one layer out. {@code CommitHandler} catches {@code RuntimeException} and, when the
 * connectivity monitor says offline, <b>queues the commit for the reconnect drain</b>. An abandonment caught
 * there would queue work the user just asked to stop, and it would sync later without them. Frontends catch this
 * type first, ahead of their failure handling.
 *
 * <h2>The message is the safe point's, not the thrower's</h2>
 * §4's rule is that a stop the user cannot trust is worse than no stop at all, so what the user is told is
 * written beside the reason the point is safe — in {@link SafePoint} — rather than composed at each throw site,
 * where the two would drift.
 */
public final class OperationAbandoned extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final SafePoint safePoint;

    public OperationAbandoned(SafePoint safePoint) {
        super(Objects.requireNonNull(safePoint, "safePoint").describe());
        this.safePoint = safePoint;
    }

    /** Where it stopped — so a frontend can say more than the message if it has somewhere to say it. */
    public SafePoint safePoint() {
        return safePoint;
    }
}
