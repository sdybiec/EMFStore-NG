package com.humanfactor.emf.repository.clientkit.net;

import com.humanfactor.emf.repository.client.health.ClientHealth;
import com.humanfactor.emf.repository.client.health.ClientState;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The monitor driven from {@link ClientHealth}, so reachability is observed once instead of classified twice.
 *
 * <p>Before this the workbench caught an exception around every server call, handed it to
 * {@code reportFailure(Throwable)}, and the monitor inferred what the transport had already known structurally.
 * Two readings of one fact, in two modules, with nothing to notice if one of them changed.
 */
class ConnectivityFollowsHealthTest {

    private static ConnectivityMonitor monitorFollowing(ClientHealth health) {
        // A probe that would answer "reachable" if anyone asked it. Nothing here asks: these transitions come
        // from the health, and a probe answering the same way would hide a monitor that ignored it.
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.ONLINE);
        return monitor.follow(health);
    }

    @Test
    void aFailedExchangeTakesTheMonitorOffline() {
        ClientHealth health = new ClientHealth();
        ConnectivityMonitor monitor = monitorFollowing(health);

        health.exchangeFailed();

        assertEquals(Connectivity.OFFLINE, monitor.state());
    }

    @Test
    void aRefusedExchangeDoesNotTakeItOffline() {
        // The rule the shared classifier exists for, observed through the wiring rather than asserted twice: the
        // server answered, and the answer was no. Telling a user they are offline here would have them recovering
        // work that was never at risk.
        ClientHealth health = new ClientHealth();
        ConnectivityMonitor monitor = monitorFollowing(health);

        health.exchangeFailed();
        assertEquals(Connectivity.OFFLINE, monitor.state());

        health.exchangeAnswered(); // a 403/409/423 — a completed round trip
        assertEquals(Connectivity.ONLINE, monitor.state());
    }

    @Test
    void anOfflineAndDriftedClientIsStillReportedOffline() {
        // THE TRAP, and the reason the monitor follows reachability rather than ClientState. The state carries a
        // precedence -- DRIFTED outranks OFFLINE, because a user whose replica diverged needs to hear that first
        // -- so anything mapping states to reachability would read DRIFTED and call this client online.
        ClientHealth health = new ClientHealth();
        ConnectivityMonitor monitor = monitorFollowing(health);

        health.driftDetected();
        health.exchangeFailed();

        assertEquals(ClientState.DRIFTED, health.state(), "the state hides the network behind the worse problem");
        assertEquals(Connectivity.OFFLINE, monitor.state(), "the monitor must not be fooled by that precedence");
    }

    @Test
    void nothingIsReportedBeforeTheFirstExchange() {
        // "Nobody has tried" is not "it did not work". A monitor told ONLINE on the strength of no evidence is
        // reporting a guess as an observation, and it would be doing so at exactly the moment a user is deciding
        // whether to trust the thing.
        ClientHealth health = new ClientHealth();
        List<Connectivity> seen = new ArrayList<>();
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.CHECKING);
        monitor.addListener(seen::add);
        monitor.follow(health);

        health.commitAttempted(); // not an exchange outcome

        assertEquals(List.of(), seen, "no transition was invented from an event that says nothing about the wire");
        assertEquals(Connectivity.CHECKING, monitor.state());
    }

    @Test
    void onlyTransitionsAreReported() {
        ClientHealth health = new ClientHealth();
        List<Connectivity> seen = new ArrayList<>();
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.ONLINE);
        monitor.addListener(seen::add);
        monitor.follow(health);

        health.exchangeSucceeded();
        health.exchangeSucceeded();
        health.exchangeSucceeded();
        assertEquals(List.of(), seen, "three successes on an already-online monitor are not three transitions");

        health.exchangeFailed();
        health.exchangeFailed();
        assertEquals(List.of(Connectivity.OFFLINE), seen, "and two failures are one");
    }

    @Test
    void checkingRemainsTheMonitorsOwn() {
        // CHECKING is the interval during which a probe THIS MONITOR started is in flight. A health fed by
        // outcomes has no event for "something began" -- all nineteen of its events are things that finished --
        // so following it can never produce this state, and does not try to.
        ClientHealth health = new ClientHealth();
        List<Connectivity> seen = new ArrayList<>();
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.OFFLINE);
        monitor.addListener(seen::add);
        monitor.follow(health);

        health.exchangeSucceeded();
        assertTrue(!seen.contains(Connectivity.CHECKING), "the health cannot produce CHECKING");

        monitor.checkNow();
        assertTrue(seen.contains(Connectivity.CHECKING), "and the monitor still can, on its own probe");
    }

    @Test
    void aThrowingMonitorCannotBreakTheExchangeThatInformedIt() {
        ClientHealth health = new ClientHealth();
        health.onReachabilityChange(reachable -> {
            throw new IllegalStateException("a listener misbehaving");
        });

        health.exchangeFailed(); // must not propagate

        assertEquals(ClientState.OFFLINE, health.state());
    }
}
