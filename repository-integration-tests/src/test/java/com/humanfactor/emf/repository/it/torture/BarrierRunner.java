package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.torture.EditGenerator.OpKind;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.IntFunction;

/**
 * The <b>real-thread contention</b> runner (design note §"Option 3", sub-option 3b) — the concurrent counterpart to
 * {@link TortureHarness}'s single-threaded {@link LogicalScheduler}. Each actor gets its own thread; a
 * {@link CyclicBarrier} lines all actors up at the top of every round so their edits and commits fire together and
 * genuinely race the server's commit coordinator — the lost-update / rebase-storm interleavings the logical scheduler,
 * running one step at a time, can never produce.
 *
 * <p><b>Substrate.</b> One in-process {@link RepositoryService} shared by every actor (design note §"The one enabling
 * fact"). The server itself now provides the safety the actors need: {@code VersioningEngine} guards its reads and
 * writes with a read/write lock, so a rebase's multi-call chain walk ({@code getChanges} / {@code resolve}) is a
 * consistent snapshot against a concurrent commit's append — the finding-#5 fix, which is why this runner needs no
 * harness-side serialization and the actors talk to the shared service directly. What is under test is client
 * convergence under genuine real-thread <em>ordering</em> of concurrent commits. (The server coordinator's own
 * many-thread races are covered separately by {@code ConcurrencyInvariantTest}.)
 *
 * <p><b>Determinism.</b> Each actor's edit stream stays a pure function of the seed (its own seeded {@link Random}), so
 * <em>what</em> every actor does is reproducible; only the <em>interleaving</em> of concurrent commits is real-thread
 * non-deterministic — which is the whole point of 3b, and why it is gated and prints its seed on failure. The final
 * drain and the {@link ConvergenceOracle} run single-threaded, so convergence is asserted against a quiescent server.
 */
final class BarrierRunner {

    private BarrierRunner() {
    }

    /** Real-thread contention over the default Tier-A substrate: one shared in-process {@link RepositoryService}. */
    static TortureHarness.Result run(ScenarioSpec spec) throws Exception {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        return run(spec, service,
                p -> service.share(TortureHarness.PROJECT_ID, p, TortureHarness.SEED_LOG).id(),
                i -> Backend.forService(service));
    }

    /**
     * Real-thread contention over an arbitrary substrate (design note §"Option 1"): the caller supplies how to share
     * the seed, which {@link Backend} actor {@code i} races against, and the {@code oracle} service the
     * {@link ConvergenceOracle} reads once quiescent. Tier&nbsp;A passes one shared service for all three; the
     * Tier&nbsp;D {@code JdbcTortureRunner} pins each actor to its own fleet node over a shared datastore, so the barrier
     * makes concurrent commits genuinely race the <em>cross-node</em> JDBC commit coordinator and lock store.
     */
    static TortureHarness.Result run(ScenarioSpec spec, RepositoryService oracle,
                                     Function<Project, VersionId> share, IntFunction<Backend> backendFor)
            throws Exception {
        ClientActor.resetOppositeDecisions(); // the tally is per run, not per JVM
        TortureHarness.Bootstrap boot = TortureHarness.bootstrap(spec, null, oracle, share, backendFor);
        List<ClientActor> actors = boot.actors();
        int n = actors.size();

        AtomicLong clock = new AtomicLong(2_000); // distinct, increasing commit timestamps; never Instant.now()
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CyclicBarrier roundBarrier = new CyclicBarrier(n);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<?>> futures = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                ClientActor actor = actors.get(i);
                // Per-actor seeded RNG: reproducible edit stream, and no Random shared across threads.
                Random rnd = new Random(spec.seed() * 0x9E3779B97F4A7C15L + (i + 1));
                futures.add(pool.submit(() -> runActor(spec, actor, rnd, roundBarrier, clock, failure)));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (ExecutionException e) {
                    failure.compareAndSet(null, e.getCause());
                }
            }
        } finally {
            pool.shutdownNow();
        }
        if (failure.get() != null) {
            throw new AssertionError("real-thread contention run failed for seed=" + spec.seed(), failure.get());
        }

        // Final drain — single-threaded, uncontended — so every still-divergent actor commits and everyone reaches the
        // one head. Convergence is required here (sync, not trySync); the oracle then compares a quiescent server.
        long clk = clock.get();
        for (ClientActor actor : actors) {
            actor.sync(new LogMessage(actor.name(), Instant.ofEpochSecond(clk++), "final sync"));
        }
        for (ClientActor actor : actors) {
            actor.drainToHead();
        }
        ConvergenceOracle.assertConverged(oracle, TortureHarness.PROJECT_ID, boot.baseVersion(), actors);

        int commits = actors.stream().mapToInt(ClientActor::commits).sum();
        int rebases = actors.stream().mapToInt(ClientActor::rebases).sum();
        Map<OpKind, Integer> coverage = new EnumMap<>(OpKind.class);
        for (ClientActor actor : actors) {
            actor.coverage().forEach((kind, k) -> coverage.merge(kind, k, Integer::sum));
        }
        // No crash, power-cut, node-death or lost-answer axis in the contended runner: real threads race the same
        // base, and a fault there would confound "lost the race" with "lost the machine". All four tallies are
        // therefore zero by construction.
        for (ClientActor actor : actors) {
            actor.close(); // see TortureHarness.runScheduled: an open handle refuses the scratch-tree delete on Windows
        }
        return new TortureHarness.Result(spec.clients() * spec.rounds(), commits, rebases, 0, 0, 0, 0,
                coverage, ClientActor.oppositeDecisions());
    }

    /**
     * How long an actor will wait at the round barrier before calling it a deadlock.
     *
     * <h2>Why a timeout, when {@code barrier.reset()} is supposed to be the unblock</h2>
     * It is, and it is not sufficient. {@code reset()} breaks the generation the failing actor can see; a peer that
     * has not parked yet arrives afterwards, parks on the <em>fresh</em> generation, and waits for parties that have
     * all exited. The run then hangs rather than fails — and a hang is strictly worse than a failure, because the
     * exception that caused it stays inside an {@code AtomicReference} nobody ever reads.
     *
     * <p>Not hypothetical. A reactor build sat on this for <b>72 minutes</b> with one actor parked at
     * {@code runActor} and {@code main} parked on {@code f.get()}, and the real error — the whole reason the actor
     * failed — was only recoverable from a thread dump. The timeout converts that into a named failure in a minute.
     */
    private static final long BARRIER_TIMEOUT_SECONDS = 60;

    /** One actor's whole run: each round, meet the barrier, then edit and (probabilistically) best-effort commit. */
    private static Object runActor(ScenarioSpec spec, ClientActor actor, Random rnd, CyclicBarrier barrier,
                                   AtomicLong clock, AtomicReference<Throwable> failure) {
        try {
            for (int round = 0; round < spec.rounds(); round++) {
                if (failure.get() != null) {
                    // A peer has already failed. Leave rather than park on a barrier no one else will reach.
                    break;
                }
                long editSeed = rnd.nextLong();
                boolean sync = rnd.nextDouble() < spec.syncProbability();
                // line every actor up so this round's edits + commits collide
                barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                actor.edit(spec.editsPerRound(), editSeed);
                if (sync) {
                    // Best-effort: losing the race this round is contention, not a failure — pending carries forward.
                    actor.trySync(new LogMessage(actor.name(), Instant.ofEpochSecond(clock.getAndIncrement()), "round sync"));
                }
            }
        } catch (BrokenBarrierException peerDied) {
            // A peer threw and reset the barrier; its cause is the real failure — don't record this derived one.
        } catch (TimeoutException parkedAlone) {
            failure.compareAndSet(null, new IllegalStateException(
                    "actor " + actor.name() + " waited " + BARRIER_TIMEOUT_SECONDS + "s at the round barrier and no "
                            + "peer arrived. A peer failed and reset a generation this actor had not reached yet; "
                            + "the failure recorded first is the real one.", parkedAlone));
        } catch (Throwable t) {
            failure.compareAndSet(null, t);
            barrier.reset(); // unblock any peers parked on the barrier so the pool can drain instead of deadlocking
        }
        return null;
    }
}
