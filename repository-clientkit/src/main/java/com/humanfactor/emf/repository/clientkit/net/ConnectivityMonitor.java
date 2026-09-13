package com.humanfactor.emf.repository.clientkit.net;

import com.humanfactor.emf.repository.client.health.ClientHealth;
import com.humanfactor.emf.repository.client.health.TransportFailures;
import com.humanfactor.emf.repository.clientkit.server.ReadinessProbe;
import com.humanfactor.emf.repository.transport.TransportException;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The workbench's single, workspace-wide reachability signal (ADR&nbsp;0006, Phase&nbsp;1). It replaces the scattered
 * per-call reaction to transport failures with one explicit state — {@link Connectivity#ONLINE ONLINE} /
 * {@link Connectivity#OFFLINE OFFLINE} / {@link Connectivity#CHECKING CHECKING} — that the UI can render and the
 * sync engine can drive off.
 *
 * <p><b>Passive-first, actively-confirming.</b> It learns from the outcome of the real calls the workbench already
 * makes: {@link #reportReachable()} on any server response (a 2xx <em>or</em> a domain error — the server answered),
 * and {@link #reportUnreachable()} when a round trip could not complete. {@link #reportFailure(Throwable)} classifies
 * a caught exception for you: a {@link TransportException} (or an {@link IOException}/connect-timeout cause) means
 * unreachable, while an authentication, authorization, quota, or validation error means the server is reachable and
 * merely refused the request. It never busy-polls while healthy; it only <em>actively</em> confirms with
 * {@link #checkNow()} (a {@code GET /readyz} probe) when it is in doubt — driven by an optional
 * {@linkplain #startHeartbeat heartbeat} or a user "Reconnect".
 *
 * <p>SWT-free and thread-safe: state is {@code volatile}, transitions fire listeners only on an actual change, and a
 * listener that throws cannot break the monitor. Deterministically testable — drive it with
 * {@code reportReachable}/{@code reportUnreachable}/{@code checkNow} and a fake {@link Reachability}; the heartbeat
 * (a daemon timer) is optional and separate from the state logic.
 */
public final class ConnectivityMonitor {

    /** Reachability of the server the workbench is connected to. */
    public enum Connectivity {
        /** The server is reachable — the normal state. */
        ONLINE,
        /** The server could not be reached; local editing continues, sync is deferred. */
        OFFLINE,
        /** A reachability probe is in flight (transient, between {@code OFFLINE} and a resolution). */
        CHECKING
    }

    /** Confirms whether the server is reachable right now (the production binding is a {@code GET /readyz}). */
    @FunctionalInterface
    public interface Reachability {
        boolean reachable();
    }

    private final Reachability probe;
    private final List<Consumer<Connectivity>> listeners = new CopyOnWriteArrayList<>();
    private volatile Connectivity state;

    public ConnectivityMonitor(Reachability probe) {
        this(probe, Connectivity.ONLINE);
    }

    public ConnectivityMonitor(Reachability probe, Connectivity initial) {
        this.probe = Objects.requireNonNull(probe, "probe");
        this.state = Objects.requireNonNull(initial, "initial");
    }

    /** A monitor that confirms reachability with {@code GET baseUri/readyz}, reusing {@link ReadinessProbe}. */
    public static ConnectivityMonitor overReadyz(URI baseUri) {
        Objects.requireNonNull(baseUri, "baseUri");
        ReadinessProbe readyz = ReadinessProbe.httpReadyz();
        return new ConnectivityMonitor(() -> readyz.isReady(baseUri));
    }

    public Connectivity state() {
        return state;
    }

    public boolean isOnline() {
        return state == Connectivity.ONLINE;
    }

    public boolean isOffline() {
        return state == Connectivity.OFFLINE;
    }

    /**
     * Drives this monitor from a {@link ClientHealth}, so reachability is observed once rather than classified
     * twice.
     *
     * <p>The health knows structurally: it is told by the transport whether a round trip completed, without having
     * to infer it from an exception. Following it means the workbench no longer has to catch, classify and report
     * around every call — {@link #reportFailure} stays for paths that are not instrumented, and becomes the
     * exception rather than the rule.
     *
     * <p><b>{@link Connectivity#CHECKING} is untouched by this and stays this class's own.</b> It is the interval
     * during which a probe <em>this monitor started</em> is in flight, and a health fed by outcomes has no event
     * for "something began" — every one of its nineteen is something that finished. That is not a gap in the
     * health's event set but a difference in kind: one records what happened, the other can go and ask.
     */
    public ConnectivityMonitor follow(ClientHealth health) {
        Objects.requireNonNull(health, "health");
        health.onReachabilityChange(reachable -> {
            if (reachable) {
                reportReachable();
            } else {
                reportUnreachable();
            }
        });
        return this;
    }

    /** A call reached the server (any response, even an error status) — proof it is reachable. */
    public void reportReachable() {
        transition(Connectivity.ONLINE);
    }

    /** A call could not complete a round trip to the server (transport failure). */
    public void reportUnreachable() {
        transition(Connectivity.OFFLINE);
    }

    /**
     * Report the outcome of a failed call, classifying it: a transport-level failure marks the server unreachable;
     * any other failure (the server answered with a domain error) confirms it is reachable.
     */
    public void reportFailure(Throwable failure) {
        if (isUnreachable(failure)) {
            reportUnreachable();
        } else {
            reportReachable();
        }
    }

    /**
     * Actively confirm reachability now: probe the server and settle {@link Connectivity#ONLINE} or
     * {@link Connectivity#OFFLINE}. Marks {@link Connectivity#CHECKING} while the probe is in flight. Returns the
     * resolved state. Used by the heartbeat and by an explicit "Reconnect".
     */
    public Connectivity checkNow() {
        transition(Connectivity.CHECKING);
        boolean reachable;
        try {
            reachable = probe.reachable();
        } catch (RuntimeException probeFailed) {
            reachable = false;
        }
        transition(reachable ? Connectivity.ONLINE : Connectivity.OFFLINE);
        return state;
    }

    /**
     * Start a background daemon heartbeat that {@linkplain #checkNow() probes} every {@code interval} <em>only while
     * not {@link Connectivity#ONLINE}</em> — so a healthy connection is never polled, and a lost one is re-checked
     * until it returns. The returned handle stops the heartbeat. Optional: the state logic works without it (the UI
     * or a "Reconnect" action can call {@link #checkNow()} directly).
     */
    public AutoCloseable startHeartbeat(Duration interval) {
        Objects.requireNonNull(interval, "interval");
        long millis = Math.max(1, interval.toMillis());
        ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "vellum-connectivity-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        heartbeat.scheduleWithFixedDelay(() -> {
            if (state != Connectivity.ONLINE) {
                checkNow();
            }
        }, millis, millis, TimeUnit.MILLISECONDS);
        return heartbeat::shutdownNow;
    }

    /** Subscribe to state changes (fired only on an actual transition). The handle removes the listener. */
    public AutoCloseable addListener(Consumer<Connectivity> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void transition(Connectivity next) {
        if (next == state) {
            return; // no change → no event
        }
        state = next;
        for (Consumer<Connectivity> listener : listeners) {
            try {
                listener.accept(next);
            } catch (RuntimeException listenerFailed) {
                // a listener must never break the monitor or the reporting call site
            }
        }
    }

    /** Only a failure to complete the round trip (transport/IO/connect-timeout) means the server is unreachable. */
    /**
     * Delegated to the one definition in {@code repository-client}.
     *
     * <p>This walked the cause chain itself until 2026-09-13. The rule it applied was correct and was the same rule
     * {@code RepositoryHttpClient} applies structurally when it decides between
     * {@code ClientHealth.exchangeAnswered()} and {@code exchangeFailed()} — <b>a server that refuses you is not a
     * server you cannot reach</b> — written out twice, in two modules, with nothing to notice if one changed.
     * Kept as a method rather than inlined at the call site so this class's own tests still name it.
     */
    static boolean isUnreachable(Throwable failure) {
        return TransportFailures.isUnreachable(failure);
    }
}
