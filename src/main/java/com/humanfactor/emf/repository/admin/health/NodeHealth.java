package com.humanfactor.emf.repository.admin.health;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A node's liveness/readiness state and drain lifecycle (production-readiness PROD-04). Backs the cheap,
 * unauthenticated {@code /healthz} (is the process up?) and {@code /readyz} (should the load balancer send
 * this node traffic?) probes an orchestrator polls for rolling deploys.
 *
 * <p><b>Liveness vs readiness.</b> Liveness answers "is the process alive?" — a failing {@code /healthz}
 * tells the orchestrator to <i>restart</i> the node. Readiness answers "is it safe to route traffic here?" —
 * a failing {@code /readyz} tells the load balancer to pull the node from rotation <i>without</i> killing it.
 * A node that is draining, or whose store/keyring is momentarily unreachable, is <i>live</i> but <i>not
 * ready</i>: keep it running, just stop sending it work.
 *
 * <p><b>Drain is two-phase</b> so a rolling deploy never severs in-flight work:
 * <ol>
 *   <li>{@link #beginDrain()} — {@code RUNNING → DRAINING}. {@code /readyz} flips to not-ready, so the load
 *       balancer stops sending <i>new</i> traffic and new commits are rejected — but in-flight requests are
 *       left to finish.</li>
 *   <li>{@link #completeDrain()} — {@code DRAINING → DRAINED}, after in-flight work has drained. Runs the
 *       {@link #onDrain} hooks <i>exactly once</i> (release held locks, deregister from service discovery),
 *       then the process may exit.</li>
 * </ol>
 * Releasing locks only in phase two matters: an in-flight commit may still hold a {@code sync} lock, so the
 * node must not drop locks until that work has finished.
 */
public final class NodeHealth {

    /** The node's place in its lifecycle. Only {@link #RUNNING} is ready to serve. */
    public enum State {
        RUNNING, DRAINING, DRAINED
    }

    private final AtomicReference<State> state = new AtomicReference<>(State.RUNNING);
    private final List<HealthProbe> probes = new CopyOnWriteArrayList<>();
    private final List<Runnable> onDrain = new CopyOnWriteArrayList<>();
    private volatile boolean fatal; // an unrecoverable process-level failure → /healthz fails → restart me

    /** The node's overall readiness, its lifecycle state, and each probe's result — the {@code /readyz} body. */
    public record Readiness(boolean ready, State state, List<HealthProbe.Result> checks) {
    }

    /** Registers a readiness probe (a store/keyring reachability check) run on every {@link #readiness()}. */
    public NodeHealth addReadinessProbe(HealthProbe probe) {
        probes.add(probe);
        return this;
    }

    /**
     * Registers an action run once when drain completes — release held {@code sync} locks, deregister from
     * service discovery. Hooks run in registration order and must not throw the drain off course, so each is
     * isolated: a throwing hook is swallowed after the others have run.
     */
    public NodeHealth onDrain(Runnable action) {
        onDrain.add(action);
        return this;
    }

    public State state() {
        return state.get();
    }

    /** True once drain has begun — the node no longer accepts new commits. */
    public boolean draining() {
        return state.get() != State.RUNNING;
    }

    /**
     * Liveness: is the process itself up and not fatally broken? Deliberately cheap — it never touches a
     * dependency, so a slow store cannot make the orchestrator kill an otherwise-healthy node.
     */
    public boolean live() {
        return !fatal;
    }

    /** Marks the process unrecoverably unhealthy so {@code /healthz} fails and the orchestrator restarts it. */
    public void markFatal() {
        this.fatal = true;
    }

    /**
     * Runs every readiness probe and reports the node ready iff it is {@link State#RUNNING} <i>and</i> all
     * probes are healthy. A probe that misbehaves and throws is treated as an unhealthy result, never
     * propagated — {@code /readyz} must always answer.
     */
    public Readiness readiness() {
        List<HealthProbe.Result> results = new ArrayList<>();
        boolean allHealthy = true;
        for (HealthProbe p : probes) {
            HealthProbe.Result r;
            try {
                r = p.check();
            } catch (RuntimeException e) {
                r = HealthProbe.Result.fail(p.name(), "probe threw: " + e.getClass().getSimpleName());
            }
            results.add(r);
            allHealthy &= r.healthy();
        }
        boolean ready = state.get() == State.RUNNING && allHealthy;
        return new Readiness(ready, state.get(), List.copyOf(results));
    }

    /** Phase one: {@code RUNNING → DRAINING}. Idempotent — a second call while draining is a no-op. */
    public void beginDrain() {
        state.compareAndSet(State.RUNNING, State.DRAINING);
    }

    /**
     * Phase two: {@code DRAINING → DRAINED}, running the {@link #onDrain} hooks exactly once. Passing straight
     * from {@code RUNNING} is allowed (it drains through {@code DRAINING} first); a second call is a no-op.
     */
    public void completeDrain() {
        beginDrain(); // ensure we have passed through DRAINING (readyz already reports not-ready)
        if (state.compareAndSet(State.DRAINING, State.DRAINED)) {
            for (Runnable hook : onDrain) {
                try {
                    hook.run();
                } catch (RuntimeException ignored) {
                    // A failed deregister/lock-release must not abort the remaining drain hooks.
                }
            }
        }
    }
}
