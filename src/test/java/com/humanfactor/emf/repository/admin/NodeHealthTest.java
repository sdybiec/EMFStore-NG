package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.health.HealthProbe;
import com.humanfactor.emf.repository.admin.health.NodeHealth;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for {@link NodeHealth} + {@link HealthProbe} (production-readiness PROD-04): liveness vs
 * readiness, probe aggregation, and the two-phase drain lifecycle with its run-once hooks.
 */
class NodeHealthTest {

    @Test
    void liveByDefaultAndDeadAfterMarkFatal() {
        NodeHealth h = new NodeHealth();
        assertTrue(h.live());
        h.markFatal();
        assertFalse(h.live());
    }

    @Test
    void readyWhenRunningAndAllProbesHealthy() {
        NodeHealth h = new NodeHealth()
                .addReadinessProbe(HealthProbe.of("db", () -> { /* ok */ }))
                .addReadinessProbe(HealthProbe.of("keyring", () -> { /* ok */ }));

        NodeHealth.Readiness r = h.readiness();
        assertTrue(r.ready());
        assertEquals(NodeHealth.State.RUNNING, r.state());
        assertEquals(2, r.checks().size());
        assertTrue(r.checks().stream().allMatch(HealthProbe.Result::healthy));
    }

    @Test
    void notReadyWhenAProbeFailsAndTheFailingCheckIsNamed() {
        NodeHealth h = new NodeHealth()
                .addReadinessProbe(HealthProbe.of("db", () -> { /* ok */ }))
                .addReadinessProbe(HealthProbe.of("keyring", () -> {
                    throw new IllegalStateException("HSM unreachable");
                }));

        NodeHealth.Readiness r = h.readiness();
        assertFalse(r.ready());
        HealthProbe.Result keyring = r.checks().stream()
                .filter(c -> c.name().equals("keyring")).findFirst().orElseThrow();
        assertFalse(keyring.healthy());
        assertTrue(keyring.detail().contains("HSM unreachable"));
    }

    @Test
    void aProbeThatThrowsBecomesUnhealthyNotPropagated() {
        // A custom probe whose check() itself throws (not via HealthProbe.of) must not break /readyz.
        NodeHealth h = new NodeHealth().addReadinessProbe(new HealthProbe() {
            @Override
            public String name() {
                return "rogue";
            }

            @Override
            public HealthProbe.Result check() {
                throw new RuntimeException("boom");
            }
        });

        NodeHealth.Readiness r = h.readiness(); // must not throw
        assertFalse(r.ready());
        assertFalse(r.checks().get(0).healthy());
    }

    @Test
    void drainingFlipsReadinessToNotReadyEvenWithHealthyProbes() {
        NodeHealth h = new NodeHealth().addReadinessProbe(HealthProbe.of("db", () -> { /* ok */ }));
        assertTrue(h.readiness().ready());

        h.beginDrain();
        assertTrue(h.draining());
        NodeHealth.Readiness r = h.readiness();
        assertFalse(r.ready());
        assertEquals(NodeHealth.State.DRAINING, r.state());
        // still LIVE though — the node is drained, not dead.
        assertTrue(h.live());
    }

    @Test
    void completeDrainRunsHooksExactlyOnceAndReachesDrained() {
        AtomicInteger releases = new AtomicInteger();
        AtomicInteger deregisters = new AtomicInteger();
        NodeHealth h = new NodeHealth()
                .onDrain(releases::incrementAndGet)
                .onDrain(deregisters::incrementAndGet);

        h.beginDrain();
        h.completeDrain();
        h.completeDrain(); // idempotent — hooks must not run twice

        assertEquals(NodeHealth.State.DRAINED, h.state());
        assertEquals(1, releases.get());
        assertEquals(1, deregisters.get());
    }

    @Test
    void completeDrainFromRunningPassesThroughDraining() {
        AtomicBoolean released = new AtomicBoolean();
        NodeHealth h = new NodeHealth().onDrain(() -> released.set(true));

        h.completeDrain(); // straight from RUNNING
        assertEquals(NodeHealth.State.DRAINED, h.state());
        assertTrue(released.get());
    }

    @Test
    void aThrowingDrainHookDoesNotAbortTheRest() {
        AtomicBoolean secondRan = new AtomicBoolean();
        NodeHealth h = new NodeHealth()
                .onDrain(() -> {
                    throw new RuntimeException("deregister failed");
                })
                .onDrain(() -> secondRan.set(true));

        h.completeDrain(); // must not propagate the first hook's failure
        assertEquals(NodeHealth.State.DRAINED, h.state());
        assertTrue(secondRan.get());
    }

    @Test
    void healthProbeOfReportsTheFailureDetail() {
        HealthProbe.Result ok = HealthProbe.of("db", () -> { /* ok */ }).check();
        assertTrue(ok.healthy());
        assertEquals("db", ok.name());

        HealthProbe.Result bad = HealthProbe.of("db", () -> {
            throw new IllegalStateException("connection refused");
        }).check();
        assertFalse(bad.healthy());
        assertTrue(bad.detail().contains("connection refused"));
    }
}
