package com.humanfactor.emf.repository.clientkit.session;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The workbench's single client-side session state machine for one server (ADR&nbsp;0006, Phase&nbsp;1). It collapses
 * the three previously-disconnected notions of "logged in" — the SDK {@code UserSession} lease, the
 * {@code ServerConnection} holder, and the transport's own session token — into one observable state the UI and
 * command enablement read, so an expired or recovering session shows a transient status instead of surfacing as an
 * unrelated failure.
 *
 * <p>The states:
 * <ul>
 *   <li>{@link State#DISCONNECTED} — no identity (never connected, or logged out).</li>
 *   <li>{@link State#AUTHENTICATING} — a login is in flight.</li>
 *   <li>{@link State#AUTHENTICATED} — logged in with a live token; the normal working state.</li>
 *   <li>{@link State#REAUTHENTICATING} — the server session expired and the transport is transparently re-logging in
 *       (the recovery the {@code RepositoryHttpClient} performs). Identity is still held; this is a brief blip, not a
 *       failure.</li>
 *   <li>{@link State#EXPIRED} — re-authentication was refused (credentials revoked/changed); the identity is lost and
 *       the user must re-enter credentials.</li>
 * </ul>
 *
 * <p>Transitions are driven by explicit calls from the connect flow and the transport's re-authentication hook;
 * illegal transitions are ignored (a stray {@link #reauthenticated()} with no re-auth in flight is a no-op), so
 * out-of-order events from the transport cannot corrupt the state. SWT-free, thread-safe, and headless-testable:
 * state is {@code volatile}, listeners fire only on an actual change, and a throwing listener cannot break the
 * machine.
 */
public final class ClientSession {

    /** The client-side authentication lifecycle. Reachability is a separate axis (see {@code ConnectivityMonitor}). */
    public enum State {
        DISCONNECTED,
        AUTHENTICATING,
        AUTHENTICATED,
        REAUTHENTICATING,
        EXPIRED
    }

    private final String serverId;
    private final List<Consumer<State>> listeners = new CopyOnWriteArrayList<>();
    private volatile State state = State.DISCONNECTED;
    private volatile String username; // the authenticated principal while identity is held; null otherwise

    public ClientSession(String serverId) {
        this.serverId = Objects.requireNonNull(serverId, "serverId");
    }

    public String serverId() {
        return serverId;
    }

    public State state() {
        return state;
    }

    /** The authenticated user while an identity is held ({@code AUTHENTICATED}/{@code REAUTHENTICATING}), else empty. */
    public Optional<String> username() {
        return Optional.ofNullable(username);
    }

    /**
     * Whether the workbench currently holds a usable identity — {@link State#AUTHENTICATED} or, transiently,
     * {@link State#REAUTHENTICATING}. Server actions stay enabled across a re-auth blip; only a truly lost identity
     * ({@link State#DISCONNECTED}/{@link State#EXPIRED}) disables them.
     */
    public boolean isAuthenticated() {
        return state == State.AUTHENTICATED || state == State.REAUTHENTICATING;
    }

    /** A login has begun. */
    public void authenticating() {
        transition(State.AUTHENTICATING);
    }

    /** Login succeeded as {@code username}. */
    public void authenticated(String username) {
        this.username = Objects.requireNonNull(username, "username");
        transition(State.AUTHENTICATED);
    }

    /** Login failed (bad credentials / unreachable host): back to {@link State#DISCONNECTED}. */
    public void authenticationFailed() {
        this.username = null;
        transition(State.DISCONNECTED);
    }

    /** The transport is transparently re-establishing an expired server session. No-op unless {@code AUTHENTICATED}. */
    public void reauthenticating() {
        if (state == State.AUTHENTICATED) {
            transition(State.REAUTHENTICATING);
        }
    }

    /** Re-authentication succeeded — back to {@link State#AUTHENTICATED}. No-op unless {@code REAUTHENTICATING}. */
    public void reauthenticated() {
        if (state == State.REAUTHENTICATING) {
            transition(State.AUTHENTICATED);
        }
    }

    /** Re-authentication was refused (credentials no longer valid): the identity is lost, {@link State#EXPIRED}. */
    public void reauthenticationFailed() {
        this.username = null;
        transition(State.EXPIRED);
    }

    /** The user logged out (or disconnected): back to {@link State#DISCONNECTED}. */
    public void loggedOut() {
        this.username = null;
        transition(State.DISCONNECTED);
    }

    /** Subscribe to state changes (fired only on an actual transition). The handle removes the listener. */
    public AutoCloseable addListener(Consumer<State> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void transition(State next) {
        if (next == state) {
            return;
        }
        state = next;
        for (Consumer<State> listener : listeners) {
            try {
                listener.accept(next);
            } catch (RuntimeException listenerFailed) {
                // a listener must never break the state machine
            }
        }
    }
}
