package com.humanfactor.emf.repository.clientkit.net;

import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.transport.TransportException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The workspace-wide reachability signal (ADR&nbsp;0006, Phase&nbsp;1): passive learning from call outcomes, active
 * confirmation via a probe, change-only listener events, and the crucial classification that an <em>auth</em> error
 * (the server answered) is not an offline signal while a <em>transport</em> failure is.
 */
class ConnectivityMonitorTest {

    @Test
    void startsOnlineAndReportsState() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true);
        assertSame(Connectivity.ONLINE, monitor.state());
        assertTrue(monitor.isOnline());
        assertFalse(monitor.isOffline());
    }

    @Test
    void aTransportFailureGoesOffline_anAuthErrorDoesNot() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true);

        monitor.reportFailure(new AuthenticationException("no such session"));
        assertSame(Connectivity.ONLINE, monitor.state(), "a 401 means the server answered — still reachable");

        monitor.reportFailure(new AccessDeniedException("admin may not WRITE"));
        assertSame(Connectivity.ONLINE, monitor.state(), "a 403 is a domain answer, not an outage");

        monitor.reportFailure(new TransportException("transport failure", new IOException("connection refused")));
        assertSame(Connectivity.OFFLINE, monitor.state(), "a transport failure means unreachable");
    }

    @Test
    void aRawIoExceptionCauseAlsoCountsAsUnreachable() {
        assertTrue(ConnectivityMonitor.isUnreachable(new TransportException("x", new IOException("reset"))));
        assertTrue(ConnectivityMonitor.isUnreachable(new IOException("dns")));
        assertFalse(ConnectivityMonitor.isUnreachable(new AuthenticationException("expired")));
        assertFalse(ConnectivityMonitor.isUnreachable(new IllegalStateException("app bug")));
    }

    @Test
    void aSuccessfulCallReturnsOnline() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.OFFLINE);
        assertSame(Connectivity.OFFLINE, monitor.state());
        monitor.reportReachable();
        assertSame(Connectivity.ONLINE, monitor.state(), "any server response recovers the state");
    }

    @Test
    void checkNowProbesAndSettles() {
        AtomicBoolean reachable = new AtomicBoolean(false);
        ConnectivityMonitor monitor = new ConnectivityMonitor(reachable::get, Connectivity.OFFLINE);

        assertSame(Connectivity.OFFLINE, monitor.checkNow(), "probe says down → OFFLINE");

        reachable.set(true);
        assertSame(Connectivity.ONLINE, monitor.checkNow(), "probe says up → ONLINE");
    }

    @Test
    void aProbeThatThrowsIsTreatedAsUnreachable() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> {
            throw new RuntimeException("probe blew up");
        });
        assertSame(Connectivity.OFFLINE, monitor.checkNow());
    }

    @Test
    void listenersFireOnlyOnAChange() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true);
        List<Connectivity> seen = new ArrayList<>();
        monitor.addListener(seen::add);

        monitor.reportReachable();      // already ONLINE → no event
        monitor.reportUnreachable();    // ONLINE → OFFLINE
        monitor.reportUnreachable();    // still OFFLINE → no event
        monitor.reportReachable();      // OFFLINE → ONLINE

        assertEquals(List.of(Connectivity.OFFLINE, Connectivity.ONLINE), seen);
    }

    @Test
    void checkNowEmitsCheckingThenResolution() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> false, Connectivity.ONLINE);
        List<Connectivity> seen = new ArrayList<>();
        monitor.addListener(seen::add);
        monitor.checkNow();
        assertEquals(List.of(Connectivity.CHECKING, Connectivity.OFFLINE), seen);
    }

    @Test
    void aThrowingListenerDoesNotBreakTheMonitor() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true);
        monitor.addListener(state -> {
            throw new RuntimeException("bad listener");
        });
        AtomicBoolean reached = new AtomicBoolean();
        monitor.addListener(state -> reached.set(true));
        monitor.reportUnreachable();
        assertSame(Connectivity.OFFLINE, monitor.state());
        assertTrue(reached.get(), "a throwing listener does not stop the others or the transition");
    }

    @Test
    void removingAListenerStopsItsEvents() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true);
        List<Connectivity> seen = new ArrayList<>();
        AutoCloseable handle = monitor.addListener(seen::add);
        monitor.reportUnreachable();
        try {
            handle.close();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        monitor.reportReachable();
        assertEquals(List.of(Connectivity.OFFLINE), seen, "no events after the listener is removed");
    }
}
