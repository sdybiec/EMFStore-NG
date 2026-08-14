package com.humanfactor.emf.repository.clientkit.net;

import com.humanfactor.emf.repository.clientkit.net.ConnectionStatus.Severity;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;
import com.humanfactor.emf.repository.clientkit.session.ClientSession.State;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The status-bar derivation (ADR&nbsp;0006, Phase&nbsp;1): the pure mapping from the session and connectivity axes to
 * the one badge the user sees, including the precedence that session concerns (expired / reconnecting) win over
 * reachability.
 */
class ConnectionStatusTest {

    @Test
    void noSessionIsNotConnected() {
        assertSame(ConnectionStatus.NOT_CONNECTED, ConnectionStatus.of(null, Connectivity.ONLINE));
        assertSame(ConnectionStatus.NOT_CONNECTED, ConnectionStatus.of(State.DISCONNECTED, Connectivity.OFFLINE));
    }

    @Test
    void authenticatedReflectsReachability() {
        assertSame(ConnectionStatus.ONLINE, ConnectionStatus.of(State.AUTHENTICATED, Connectivity.ONLINE));
        assertSame(ConnectionStatus.OFFLINE, ConnectionStatus.of(State.AUTHENTICATED, Connectivity.OFFLINE));
        assertSame(ConnectionStatus.RECONNECTING, ConnectionStatus.of(State.AUTHENTICATED, Connectivity.CHECKING));
    }

    @Test
    void sessionConcernsWinOverReachability() {
        // Reconnecting or expired take priority even if the network momentarily probes reachable/unreachable.
        assertSame(ConnectionStatus.RECONNECTING, ConnectionStatus.of(State.REAUTHENTICATING, Connectivity.ONLINE));
        assertSame(ConnectionStatus.RECONNECTING, ConnectionStatus.of(State.AUTHENTICATING, Connectivity.OFFLINE));
        assertSame(ConnectionStatus.EXPIRED, ConnectionStatus.of(State.EXPIRED, Connectivity.ONLINE));
        assertSame(ConnectionStatus.EXPIRED, ConnectionStatus.of(State.EXPIRED, Connectivity.OFFLINE));
    }

    @Test
    void aNullMonitorIsTreatedAsOnline() {
        assertSame(ConnectionStatus.ONLINE, ConnectionStatus.of(State.AUTHENTICATED, null));
    }

    @Test
    void everyStatusHasALabelAndSeverity() {
        assertEquals("Online", ConnectionStatus.ONLINE.label());
        assertSame(Severity.OK, ConnectionStatus.ONLINE.severity());
        assertSame(Severity.ERROR, ConnectionStatus.OFFLINE.severity());
        assertSame(Severity.ERROR, ConnectionStatus.EXPIRED.severity());
        assertSame(Severity.WARN, ConnectionStatus.RECONNECTING.severity());
        assertSame(Severity.NEUTRAL, ConnectionStatus.NOT_CONNECTED.severity());
    }
}
