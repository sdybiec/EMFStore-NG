package com.humanfactor.emf.repository.clientkit.net;

import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;
import com.humanfactor.emf.repository.clientkit.session.ClientSession;

/**
 * The single user-facing connection status shown in the workbench status bar (ADR&nbsp;0006, Phase&nbsp;1), derived
 * from the two orthogonal axes — the {@link ClientSession} authentication state and the {@link ConnectivityMonitor}
 * reachability state. Keeping the derivation here (SWT-free) makes the "which badge do we show" logic a pure,
 * headless-testable function; the RCP contribution only maps {@link #severity()} to a colour and renders
 * {@link #label()}.
 *
 * <p>Precedence, most-urgent first: a lost identity ({@link #EXPIRED}) and a transient re-auth
 * ({@link #RECONNECTING}) are about the <em>session</em> and take priority over reachability, because they need the
 * user's attention (re-enter credentials) or explain the pause; a healthy identity then reflects reachability
 * ({@link #ONLINE} / {@link #OFFLINE}); and with no session at all it is simply {@link #NOT_CONNECTED}.
 */
public enum ConnectionStatus {

    /** No server connection (never connected, or logged out / disconnected). */
    NOT_CONNECTED("Not connected", Severity.NEUTRAL),
    /** Connected, authenticated, and the server is reachable — the normal working state. */
    ONLINE("Online", Severity.OK),
    /** Re-establishing the connection: logging in, transparently re-authenticating, or confirming reachability. */
    RECONNECTING("Reconnecting…", Severity.WARN),
    /** Authenticated but the server is currently unreachable — editing continues locally; sync is deferred. */
    OFFLINE("Offline", Severity.ERROR),
    /** The session could not be re-established (credentials no longer valid) — the user must sign in again. */
    EXPIRED("Session expired", Severity.ERROR);

    /** How prominently the status bar should render the badge. */
    public enum Severity { OK, WARN, ERROR, NEUTRAL }

    private final String label;
    private final Severity severity;

    ConnectionStatus(String label, Severity severity) {
        this.label = label;
        this.severity = severity;
    }

    public String label() {
        return label;
    }

    public Severity severity() {
        return severity;
    }

    /**
     * Derive the status from the two axes. {@code session == null} (or {@link ClientSession.State#DISCONNECTED}) means
     * no connection; a {@code null} {@code connectivity} is treated as {@link Connectivity#ONLINE} (a session with no
     * monitor yet). Session concerns (expired / reconnecting) win over reachability, then a live session reflects the
     * monitor.
     */
    public static ConnectionStatus of(ClientSession.State session, Connectivity connectivity) {
        if (session == null) {
            return NOT_CONNECTED;
        }
        return switch (session) {
            case DISCONNECTED -> NOT_CONNECTED;
            case EXPIRED -> EXPIRED;
            case AUTHENTICATING, REAUTHENTICATING -> RECONNECTING;
            case AUTHENTICATED -> switch (connectivity == null ? Connectivity.ONLINE : connectivity) {
                case OFFLINE -> OFFLINE;
                case CHECKING -> RECONNECTING;
                case ONLINE -> ONLINE;
            };
        };
    }
}
