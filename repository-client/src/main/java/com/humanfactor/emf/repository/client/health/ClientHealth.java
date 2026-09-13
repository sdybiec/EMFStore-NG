package com.humanfactor.emf.repository.client.health;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * A client's counters and the one state an application shows its user — options A and B of
 * {@code docs/design/client-diagnostics-and-metrics.md} §3, in one object because the second is computed from the
 * events that feed the first.
 *
 * <h2>"A thin projection of the counters" — which turned out to be not quite true</h2>
 * That note describes option B as a projection of option A, and building it found the flaw: <b>a state cannot be
 * derived from monotonic counters alone.</b> {@code exchangesFailed=3} does not say whether the client is offline
 * now or failed three times an hour ago and recovered. Counters are totals; a state is about the latest
 * transition. So both are fed by the same events and neither is computed from the other — the projection is of
 * the <em>event stream</em>, not of the counters. The note is corrected rather than the code bent to match it.
 *
 * <p>The consequence is small and worth naming: this class holds a few booleans beside the counters, and each one
 * needs a rule for when it <em>clears</em>. Those rules are the design, and they are stated on each method.
 *
 * <h2>Listeners cannot break the client</h2>
 * A listener runs on whichever thread caused the transition — a commit thread, a stream thread — and a throwing
 * listener must not turn a successful commit into a failure. Each is isolated and a throw is swallowed after the
 * others have run, the same rule {@code NodeHealth.onDrain} follows on the server, and for the same reason the
 * diagnostics note gives: a diagnostic that destroys the thing it was reporting on is worse than none.
 *
 * <p>Thread-safe. Attach with {@code withHealth(...)} on the controller and the HTTP client; a client with none
 * attached counts nothing, which is itself an observable state rather than a silent default.
 */
public final class ClientHealth {

    private final ClientMetrics metrics = new ClientMetrics();
    private final List<Consumer<ClientState>> listeners = new CopyOnWriteArrayList<>();

    /**
     * Where incidents go, {@link IncidentRecorder#OFF} until an embedder asks for capture.
     *
     * <p>A null object rather than a nullable field, so every call site is a plain call: the alternative is a check
     * at each of a dozen places, and the one somebody forgets is a {@code NullPointerException} thrown from the
     * diagnostics while handling the failure the diagnostics exist for.
     *
     * <p>Off by default because a capture is a standing cost and a standing obligation, and because
     * {@link IncidentRecorder#isCapturing()} then answers honestly for an application that wants to say
     * <em>nobody was looking</em> rather than <em>nothing went wrong</em>.
     */
    private volatile IncidentRecorder incidents = IncidentRecorder.OFF;

    /**
     * Listeners for the narrower question <em>did the server answer?</em>, separate from the state listeners.
     *
     * <p>Separate because the two answer different questions and a caller that wants one does not want the other.
     * {@code ClientState} carries a precedence — {@code DRIFTED} outranks {@code OFFLINE}, because a user whose
     * replica has diverged needs to be told that before they are told about the network — so <b>a state listener
     * cannot be used to derive reachability</b>: a client that is both drifted and offline reports {@code DRIFTED},
     * and anything mapping states to reachability would call that reachable. This fires on the underlying fact
     * instead, which has no precedence to lose.
     */
    private final List<Consumer<Boolean>> reachabilityListeners = new CopyOnWriteArrayList<>();

    /** The last thing the transport told us, so a transition is only reported when it is one. */
    private volatile Boolean lastReported;

    // The latest-transition facts a state needs and counters cannot supply. Guarded by `this`; the state itself
    // is volatile so a reader never blocks on a writer.
    private boolean everExchanged;
    private boolean lastExchangeFailed;
    private boolean underPressure;
    private boolean reauthenticating;
    private boolean drifted;
    private boolean blocked;

    private volatile ClientState state = ClientState.UNKNOWN;

    /** The counters. Snapshot them rather than reading one at a time — see {@link ClientMetricsSnapshot}. */
    public ClientMetrics metrics() {
        return metrics;
    }

    /** What to show a user right now. */
    public ClientState state() {
        return state;
    }

    /**
     * Turns on incident capture, into {@code recorder}.
     *
     * <p>Separate from the counters on purpose. A counter answers <em>how often</em> and a state answers <em>what
     * now</em>; an incident answers <em>what went wrong, the first time it did</em>, and those are three questions
     * asked by three different people. Folding them into one instrument serves all three badly.
     */
    public ClientHealth withIncidents(IncidentRecorder recorder) {
        this.incidents = recorder == null ? IncidentRecorder.OFF : recorder;
        return this;
    }

    /** Where incidents are going. Never null — {@link IncidentRecorder#OFF} when capture is not on. */
    public IncidentRecorder incidents() {
        return incidents;
    }

    /**
     * Registers a listener called when the answer to <em>is the server reachable?</em> changes.
     *
     * <p>True when an exchange completed — <b>including one the server refused</b>, because a 403, a 409 or a 423
     * all mean the round trip finished and the answer was no. False only when no answer arrived at all. This is
     * the same rule {@link TransportFailures#isUnreachable} applies to a caught exception, stated once and observed
     * from the side that already knows structurally rather than inferred from a {@code Throwable}.
     *
     * <p>Changes only, and nothing is fired until the first exchange: before then there is no evidence either way,
     * and a monitor told "reachable" on the strength of nothing would be reporting a guess as an observation.
     */
    public ClientHealth onReachabilityChange(Consumer<Boolean> listener) {
        reachabilityListeners.add(Objects.requireNonNull(listener, "listener"));
        return this;
    }

    /**
     * Whether the last exchange completed, or null when none has been attempted.
     *
     * <p>Null rather than false, for the reason the state starts at {@code UNKNOWN}: <em>nobody has tried</em> is
     * not <em>it did not work</em>, and a client that has just started is not offline.
     */
    public Boolean lastExchangeReachedTheServer() {
        return lastReported;
    }

    /**
     * Registers a listener called on every <b>change</b> of state, never on a repeat.
     *
     * <p>Changes only, because an application renders a state and a listener that fired on every exchange would
     * make it re-render on every poll. The counters are where per-event volume lives.
     */
    public ClientHealth onStateChange(Consumer<ClientState> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
        return this;
    }

    /**
     * Unregisters a state listener. Removing one that was never added is a no-op.
     *
     * <p>Here because a health outlives its observers. A view that registers on open and cannot unregister on
     * close accumulates a listener per open/close cycle, and each stale one is a callback into a disposed widget
     * from whichever thread happened to cause the transition — a diagnostic breaking the client it reports on,
     * which is the one thing every listener rule in this class exists to prevent.
     */
    public void removeStateListener(Consumer<ClientState> listener) {
        listeners.remove(listener);
    }

    /** Unregisters a reachability listener, for the reason given on {@link #removeStateListener}. */
    public void removeReachabilityListener(Consumer<Boolean> listener) {
        reachabilityListeners.remove(listener);
    }

    // ---- transport events -------------------------------------------------------------------------------

    /** An exchange returned a normal answer: clears offline, clears pressure. */
    public void exchangeSucceeded() {
        metrics.exchangeSucceeded();
        synchronized (this) {
            everExchanged = true;
            lastExchangeFailed = false;
            underPressure = false;
            reauthenticating = false;
        }
        recompute();
    }

    /** A shed 503. Sets pressure, which the next successful exchange clears. */
    public void exchangeShed() {
        metrics.exchangeShed();
        pressured();
    }

    /** A draining node refused the exchange. Same state as a shed; a different counter, for a different remedy. */
    public void exchangeRefusedDraining() {
        metrics.exchangeRefusedDraining();
        pressured();
    }

    private void pressured() {
        synchronized (this) {
            everExchanged = true;
            lastExchangeFailed = false;
            underPressure = true;
        }
        recompute();
    }

    /**
     * The server answered, but with an error status that is neither a shed nor a drain — a 403, a 409, a 423.
     *
     * <p><b>Deliberately increments nothing.</b> Nobody asks a health counter how many conflicts they had; the
     * protocol outcomes that matter are counted where they are decided ({@link #commitRejectedStaleBase},
     * {@link #commitRefusedLocked}). What this event carries is the one fact the state needs and the counters
     * cannot express: <em>the server is reachable</em>. A client that is being refused is not offline, and
     * reporting it as offline would tell a user their work was unsent when the server had just answered them.
     */
    public void exchangeAnswered() {
        synchronized (this) {
            everExchanged = true;
            lastExchangeFailed = false;
            reauthenticating = false;
        }
        recompute();
    }

    /** No answer at all. Sets offline, which only a successful exchange clears. */
    public void exchangeFailed() {
        metrics.exchangeFailed();
        synchronized (this) {
            everExchanged = true;
            lastExchangeFailed = true;
        }
        recompute();
    }

    /**
     * A session is being re-established.
     *
     * <p>Cleared by the next exchange of any kind, successful or not — not by the re-authentication returning,
     * because a re-auth that fails leaves the client offline rather than still re-authenticating.
     */
    public void reauthenticating() {
        metrics.reauthenticated();
        synchronized (this) {
            reauthenticating = true;
        }
        recompute();
    }

    /** An event stream dropped. Deliberately does <b>not</b> move the state: see below. */
    public void streamDisconnected() {
        metrics.streamDisconnected();
    }

    /**
     * An event stream was re-established. Like a disconnect, counted and not reflected in the state.
     *
     * <p>A dropped stream costs this client <em>notification latency</em>, not correctness or the ability to work:
     * update and commit still function, the client just learns about remote commits by polling instead of being
     * told. Reporting that as {@code OFFLINE} would tell a user their work was at risk when it is not, and a
     * state that cries wolf is one an application stops rendering.
     */
    public void streamReconnected() {
        metrics.streamReconnected();
    }

    // ---- commit and update events ------------------------------------------------------------------------

    /** A commit was started. */
    public void commitAttempted() {
        metrics.commitAttempted();
    }

    /** A commit landed: the only thing that proves the lock is free, so the only thing that clears blocked. */
    public void commitLanded() {
        metrics.commitLanded();
        synchronized (this) {
            blocked = false;
        }
        recompute();
    }

    /**
     * A commit lost the optimistic race.
     *
     * <p>No state change, and that is the decision rather than an omission: losing a race is the ordinary,
     * expected cost of the optimistic path — measured at 45–60% of commits under contention — and a client that
     * showed a user a warning for it would be warning them about the protocol working.
     */
    public void commitRejectedStaleBase() {
        metrics.commitRejectedStaleBase();
    }

    /**
     * A commit was refused because another client holds the lock.
     *
     * <p>Stays set until this client lands a commit. Nothing weaker proves the lock is free — an update
     * succeeding says only that reads work — so a client that stops trying stays {@code BLOCKED}, which is
     * accurate: it is blocked, and it has not established otherwise.
     */
    public void commitRefusedLocked() {
        metrics.commitRefusedLocked();
        synchronized (this) {
            blocked = true;
        }
        recompute();
    }

    /** A retry budget ran out. Counted; the state follows from whatever the last exchange said. */
    public void retriesExhausted() {
        metrics.retriesExhausted();
    }

    /** An update applied {@code operations} operations. */
    public void updateApplied(int operations) {
        metrics.updateApplied(operations);
    }

    /** An update found nothing new. */
    public void updateUpToDate() {
        metrics.updateUpToDate();
    }

    // ---- drift and history --------------------------------------------------------------------------------

    /** A drift check agreed. Does not clear {@code DRIFTED} — only {@link #driftRepaired()} does; see it. */
    public void driftAgreed() {
        metrics.driftAgreed();
    }

    /** A drift check disagreed: the local model may be wrong, which outranks every other state. */
    public void driftDetected() {
        metrics.driftDetected();
        synchronized (this) {
            drifted = true;
        }
        recompute();
    }

    /** A drift check could not run. Not drift, and deliberately not a state — nothing was established. */
    public void driftUnverified() {
        metrics.driftUnverified();
    }

    /**
     * The drift was repaired — the base was rebuilt from the server and pending work replayed.
     *
     * <p>The <b>only</b> thing that clears {@code DRIFTED}, and specifically not a later agreeing check. A client
     * that drifted at v10 and agrees at v15 has agreed about v15; it has not established that the divergence it
     * found was resolved rather than committed. Clearing on agreement would make a propagated divergence look
     * like a transient one.
     */
    public void driftRepaired() {
        synchronized (this) {
            drifted = false;
        }
        recompute();
    }

    /** A history-chain comparison disagreed. Counted; not a state, because the model may be perfectly fine. */
    public void historyMismatch() {
        metrics.historyMismatch();
    }

    // ---- the projection -----------------------------------------------------------------------------------

    /** Applies the precedence declared on {@link ClientState} and notifies listeners if the answer changed. */
    private void recompute() {
        ClientState next;
        boolean reachable;
        boolean tried;
        synchronized (this) {
            next = project();
            tried = everExchanged;
            reachable = !lastExchangeFailed;
        }
        if (tried) {
            reportReachability(reachable);
        }
        if (next == state) {
            return;
        }
        state = next;
        for (Consumer<ClientState> listener : listeners) {
            try {
                listener.accept(next);
            } catch (RuntimeException broken) {
                // Swallowed after the others have run: a listener must not be able to fail the commit that
                // caused the transition. See the class note.
            }
        }
    }

    /** Fires the reachability listeners on a change only, with the same swallow rule as the state listeners. */
    private void reportReachability(boolean reachable) {
        if (lastReported != null && lastReported == reachable) {
            return;
        }
        lastReported = reachable;
        for (Consumer<Boolean> listener : reachabilityListeners) {
            try {
                listener.accept(reachable);
            } catch (RuntimeException broken) {
                // Swallowed after the others have run, as above: a monitor that throws must not be able to fail
                // the exchange that told it the truth.
            }
        }
    }

    private ClientState project() {
        if (drifted) {
            return ClientState.DRIFTED;
        }
        if (lastExchangeFailed) {
            return ClientState.OFFLINE;
        }
        if (reauthenticating) {
            return ClientState.REAUTHENTICATING;
        }
        if (blocked) {
            return ClientState.BLOCKED;
        }
        if (underPressure) {
            return ClientState.DEGRADED;
        }
        return everExchanged ? ClientState.ONLINE : ClientState.UNKNOWN;
    }
}
