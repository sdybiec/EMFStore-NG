package com.humanfactor.emf.repository.server;

import java.time.Duration;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Re-runs a long-lived channel's <b>connect-time authorization</b> while the channel is open, no more often than a
 * fixed interval — the answer to the one way a channel can outlive its grant that no event can announce.
 *
 * <h2>Why polling, when revocation is pushed</h2>
 *
 * <p>Role revocation fires a listener, so both channels drop a revoked user immediately and exactly. <b>Session
 * expiry cannot work that way.</b> {@code SessionManager} expires lazily — a session is not "removed at time T",
 * it is found dead the next time somebody resolves it — so there is no moment at which anything could notify a
 * held-open connection. A channel that authorizes once and then never asks again will keep serving a session that
 * died an hour ago, and nothing anywhere is wrong enough to notice.
 *
 * <p>So the two mechanisms are complementary rather than redundant, and the split is the point: <b>push for the
 * event we can hook, poll for the condition we cannot.</b> Revocation stays immediate; expiry, logout and
 * {@code revokeUser} are caught within one interval.
 *
 * <h2>Why the check is the channel's own gate, and why it is throttled</h2>
 *
 * <p>The caller supplies the <em>same</em> predicate it used to admit the connection — {@code headOf} for the
 * version-event stream, {@code PresenceAuthorizer.authorize} for the presence socket. Re-running the admission
 * check is what makes "still allowed" mean exactly what "allowed" meant, rather than a second, weaker rule that
 * drifts from the first.
 *
 * <p>It is throttled because a channel's tick is not evenly spaced. An idle stream ticks on its heartbeat, roughly
 * every 20 seconds — but a busy one ticks per event, and a presence socket carrying character-level cursors ticks
 * per keystroke. Re-running a full authorization on every one of those would put an ACL check on the hot path of
 * the feature least able to afford it. The interval bounds the cost per connection regardless of how chatty it is,
 * and it bounds the exposure window to itself.
 *
 * <p><b>The first call always checks.</b> The clock starts un-stamped rather than at "now", so a channel whose
 * session died between the handshake and its first tick is caught on that tick rather than one interval later.
 *
 * <p>Not thread-safe in the strict sense and deliberately so: {@code lastCheckedMillis} is a plain
 * {@code volatile}, so two threads ticking at once may both check. That costs a duplicate authorization and
 * nothing else — the outcome is the same either way — and it is cheaper than serializing a hot path to prevent it.
 */
public final class ChannelReauthorization {

    private final long intervalMillis;
    private final LongSupplier clock;
    private final BooleanSupplier stillAdmitted;

    private volatile long lastCheckedMillis = Long.MIN_VALUE;

    /**
     * @param interval      how often, at most, to re-run {@code stillAdmitted}. The exposure window for an expired
     *                      session is this long; match it to the channel's own heartbeat rather than making it
     *                      smaller, since a check between ticks cannot happen anyway
     * @param clock         millisecond clock, injected so expiry is testable without waiting for it
     * @param stillAdmitted the channel's <b>connect-time</b> gate, re-run: {@code true} to keep serving,
     *                      {@code false} to drop. It must not throw — wrap the exceptions the gate raises
     *                      (a dead session and a lost grant both mean "drop") into {@code false}
     */
    public ChannelReauthorization(Duration interval, LongSupplier clock, BooleanSupplier stillAdmitted) {
        this.intervalMillis = Objects.requireNonNull(interval, "interval").toMillis();
        this.clock = Objects.requireNonNull(clock, "clock");
        this.stillAdmitted = Objects.requireNonNull(stillAdmitted, "stillAdmitted");
    }

    /**
     * {@code true} if the channel may keep serving. Re-runs the gate when the interval has elapsed since the last
     * check, and otherwise answers {@code true} without doing any work — so a caller may call this on every tick,
     * however fast the ticks are.
     */
    public boolean stillAuthorized() {
        long now = clock.getAsLong();
        if (lastCheckedMillis != Long.MIN_VALUE && now - lastCheckedMillis < intervalMillis) {
            return true; // checked recently enough; the interval is the exposure window we accepted
        }
        lastCheckedMillis = now;
        return stillAdmitted.getAsBoolean();
    }
}
