package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.observability.PerformanceMetrics;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.validation.ConformanceAudit;
import com.humanfactor.emf.repository.validation.ConformanceFinding;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import com.humanfactor.emf.repository.validation.ConformanceRegistry;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * <b>{@code FLAG}'s validation runs off the committing thread — and says what it has not got to yet.</b>
 *
 * <h2>What slice 5 is for</h2>
 *
 * <p>{@code FLAG} validates after the append, so no verdict it reaches can refuse a commit. But it did that on
 * the committing thread and <em>inside the per-project critical section</em>, which means a flagging server paid
 * a resolve and a whole-model validation per commit and made every other writer on the project wait behind it.
 * The posture removed the refusal and not the cost. The first two tests here are that claim: the commit returns
 * while the validation has not started, and the validation runs on another thread.
 *
 * <h2>Why most of the rest are about what asynchrony costs</h2>
 *
 * <p>Moving the examination off the commit changes what silence means. "No finding for version V" meant "V was
 * examined and was clean"; it now means <em>that, or V has not been examined yet</em>, and a report cannot tell
 * them apart. So the audit publishes how far it has got, and the tests below pin both halves: a report that is a
 * lower bound while the backlog is non-empty, and an {@code examined} marker a reader can compare with a head.
 *
 * <p>The other price is paid by the incremental path. The watermark can only be advanced by a validation that
 * has <em>finished</em>, so a burst of flagged commits validates fully where the synchronous path would have
 * gone incremental. That is tested too, because it is the kind of cost that is easy to describe as a detail and
 * then be surprised by.
 *
 * <p>And nothing is ever dropped: a full queue, a refusing executor and a closed audit all send the examination
 * back to the committing thread, which is the behaviour this slice replaces. Those are the three tests that
 * matter most, because losing a finding quietly is the one failure a detection feature cannot have.
 */
class ConformanceAuditTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "commit");
    private static final String P = "p";
    private static final String OWNER = "owner";

    private ExecutorService executor;

    @AfterEach
    void stopExecutor() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    /** Objects to {@code name == "bad"}, records which overload ran, and can be made to block or throw. */
    private static final class Recording implements ModelValidator {

        final AtomicInteger full = new AtomicInteger();
        final AtomicInteger incremental = new AtomicInteger();
        final List<String> threads = new CopyOnWriteArrayList<>();
        final AtomicInteger concurrent = new AtomicInteger();
        final AtomicInteger peakConcurrent = new AtomicInteger();
        volatile CountDownLatch hold;
        volatile boolean throwing;
        /**
         * Makes the first examination wait for a second one to join it, so "they did not interleave" is a fact
         * rather than a coincidence of timing.
         *
         * <p>Without it the examinations are so fast that they never overlap even when the audit allows them
         * to — a mutation that removed the per-project single-flight left every test passing. The first
         * entrant parks until a second arrives or the timeout expires; serialized, it always expires, and the
         * cost is one such wait for the whole test.
         */
        volatile boolean waitForASecondEntrant;
        private int entered;

        private void park() {
            synchronized (this) {
                int mine = ++entered;
                if (mine > 1 || !waitForASecondEntrant) {
                    notifyAll();
                    return;
                }
                long deadline = System.nanoTime() + 400_000_000L;
                while (entered < 2) {
                    long remaining = (deadline - System.nanoTime()) / 1_000_000;
                    if (remaining <= 0) {
                        return;
                    }
                    try {
                        wait(remaining);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }

        @Override
        public List<Violation> validate(Project project) {
            full.incrementAndGet();
            return enter(project);
        }

        @Override
        public List<Violation> validate(Project resulting, ChangePackage change) {
            incremental.incrementAndGet();
            return enter(resulting);
        }

        private List<Violation> enter(Project project) {
            threads.add(Thread.currentThread().getName());
            peakConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
            try {
                park();
                CountDownLatch gate = hold;
                if (gate != null) {
                    try {
                        assertTrue(gate.await(10, TimeUnit.SECONDS), "the test never released the validator");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (throwing) {
                    throw new IllegalStateException("this validator cannot answer");
                }
                ModelElement x = project.element(X);
                Object name = x == null ? null : x.getAttribute("name");
                // startsWith rather than equals so a test can make two distinct non-conformant states in a row.
                return name instanceof String s && s.startsWith("bad")
                        ? List.of(Violation.feature("test", X.value(), "name", "name must not start with 'bad'"))
                        : List.of();
            } finally {
                concurrent.decrementAndGet();
            }
        }
    }

    /**
     * Counts {@code PersistenceProvider.version} calls per thread — a resolve's decodes, which is where a
     * governed commit's cost actually is.
     *
     * <p>A dynamic proxy because {@link InMemoryPersistenceProvider} is final. Counting by thread rather than in
     * total is the point: the claim is not that the work disappears, it is that the committing thread stops
     * doing it.
     */
    private static final class VersionReads {

        private final java.util.Map<String, AtomicInteger> byThread = new java.util.concurrent.ConcurrentHashMap<>();

        com.humanfactor.emf.repository.server.persistence.PersistenceProvider around(
                com.humanfactor.emf.repository.server.persistence.PersistenceProvider inner) {
            return (com.humanfactor.emf.repository.server.persistence.PersistenceProvider)
                    java.lang.reflect.Proxy.newProxyInstance(
                            ConformanceAuditTest.class.getClassLoader(),
                            new Class<?>[] {com.humanfactor.emf.repository.server.persistence.PersistenceProvider.class},
                            (proxy, method, args) -> {
                                if ("version".equals(method.getName())) {
                                    byThread.computeIfAbsent(Thread.currentThread().getName(),
                                            t -> new AtomicInteger()).incrementAndGet();
                                }
                                try {
                                    return method.invoke(inner, args);
                                } catch (java.lang.reflect.InvocationTargetException e) {
                                    throw e.getCause();
                                }
                            });
        }

        int on(String threadName) {
            AtomicInteger count = byThread.get(threadName);
            return count == null ? 0 : count.get();
        }

        int here() {
            return on(Thread.currentThread().getName());
        }
    }

    private static Project seed() {
        InMemoryProject p = new InMemoryProject();
        ModelElement x = ModelElement.create(X, "Thing");
        x.setAttribute("name", "orig");
        p.addElement(x);
        return p;
    }

    private static ChangePackage setName(String from, String to) {
        AbstractOperation op = new AttributeOperation(X, "name", from, to);
        return new ChangePackage(List.of(op), LOG);
    }

    private static ConformanceRegistry governs(ModelValidator validator) {
        return id -> P.equals(id) ? Optional.of(validator) : Optional.empty();
    }

    /** A flagging service over {@code executor}; a null executor means the synchronous posture. */
    private static RepositoryService flagging(ModelValidator validator, java.util.concurrent.Executor on) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(governs(validator))
                .withConformancePolicy(ConformancePolicy.FLAG_EVERY_WRITER);
        return on == null ? service : service.withAsyncConformanceAudit(on);
    }

    /** Shares the project and uploads an artifact, so the proof has something to hash. */
    private static VersionId start(RepositoryService service) {
        Version v0 = service.share(P, seed(), LOG, "mm:1");
        service.uploadMetamodel(P, "schema-A".getBytes(StandardCharsets.UTF_8));
        return v0.id();
    }

    private static ConformanceAudit auditOf(RepositoryService service) {
        return service.conformanceAudit().orElseThrow(() -> new AssertionError("no audit is attached"));
    }

    // ---- the claim ------------------------------------------------------------------------------------------

    @Test
    void theCommitReturnsWhileTheValidationHasNotStarted() throws Exception {
        executor = Executors.newSingleThreadExecutor();
        Recording validator = new Recording();
        CountDownLatch held = new CountDownLatch(1);
        validator.hold = held;
        RepositoryService service = flagging(validator, executor);
        VersionId v0 = start(service);

        Version v1 = service.commit(P, Branch.DEFAULT, v0, setName("orig", "first"), LOG, OWNER);

        // The commit is done and the version exists, while the validator is still inside the gate. That is the
        // whole of this slice: under FLAG the validation is no longer something a writer waits for.
        assertEquals(v1.id(), service.headOf(P, Branch.DEFAULT));
        assertEquals(1, auditOf(service).backlog(),
                "queued or in flight, the version is outstanding either way -- which is what the backlog has to "
                        + "mean, or a zero would not entitle a reader to trust a clean report");
        assertEquals(0, auditOf(service).audits(), "and nothing has finished examining it");
        held.countDown();
        assertTrue(auditOf(service).awaitQuiet(Duration.ofSeconds(10)), "the audit never drained");
        assertEquals(1, auditOf(service).audits());
    }

    @Test
    void andItRunsOnTheAuditsThreadRatherThanTheCommittersOwn() {
        executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "conformance-audit-under-test"));
        Recording validator = new Recording();
        RepositoryService service = flagging(validator, executor);
        VersionId v0 = start(service);

        service.commit(P, Branch.DEFAULT, v0, setName("orig", "first"), LOG, OWNER);
        assertTrue(auditOf(service).awaitQuiet(Duration.ofSeconds(10)), "the audit never drained");

        assertEquals(List.of("conformance-audit-under-test"), validator.threads,
                "the validation ran somewhere other than the executor it was given");
        assertNotEquals(Thread.currentThread().getName(), validator.threads.get(0));
    }

    /**
     * <b>The committing thread stops resolving</b>, which is where a flagged commit's cost actually was.
     *
     * <p>The two tests above prove the <em>validation</em> moved. They do not prove the <em>resolve</em> did,
     * and a mutation confirmed that: making the commit path compute the state anyway — resolve the base, apply
     * the change — left all fifteen other tests passing, because nothing observed it. On a 44,400-file library
     * that resolve was the 1.2 GB of transient heap per commit and ~2.3 kB per element of decode, so it is most
     * of what this slice claims to remove.
     *
     * <p>Measured against an ungoverned commit rather than against a number, because the absolute count depends
     * on the snapshot cadence and the engine's own laziness, and a threshold would be a different test every
     * time either changed. The claim is a comparison and it is written as one.
     */
    @Test
    void theCommittingThreadResolvesNoMoreThanAnUngovernedCommitWould() {
        VersionReads ungoverned = new VersionReads();
        RepositoryService plain = new RepositoryService(
                ungoverned.around(new InMemoryPersistenceProvider()));
        VersionId p0 = start(plain);
        plain.commit(P, Branch.DEFAULT, p0, setName("orig", "first"), LOG, OWNER);
        int baseline = ungoverned.here();

        executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "audit-thread"));
        VersionReads async = new VersionReads();
        Recording validator = new Recording();
        RepositoryService flagged = new RepositoryService(async.around(new InMemoryPersistenceProvider()))
                .withConformance(governs(validator))
                .withConformancePolicy(ConformancePolicy.FLAG_EVERY_WRITER)
                .withAsyncConformanceAudit(executor);
        VersionId a0 = start(flagged);
        flagged.commit(P, Branch.DEFAULT, a0, setName("orig", "first"), LOG, OWNER);
        int onCommitThread = async.here();
        assertTrue(auditOf(flagged).awaitQuiet(Duration.ofSeconds(10)), "the audit never drained");

        assertEquals(baseline, onCommitThread,
                "a flagged commit with an audit attached must cost the committing thread exactly what an "
                        + "ungoverned one costs: no resolve, no apply, no artifact hash, nothing inside the "
                        + "critical section");
        assertTrue(async.on("audit-thread") > 0,
                "and the decode has to have happened somewhere — on the audit's thread, which is the trade: the "
                        + "work moved and grew by one resolve, rather than disappearing");

        // And the synchronous posture is the comparison that makes the first assertion mean something: without
        // an audit the committing thread pays, which is what slices 1-4 did and what this one is for.
        VersionReads sync = new VersionReads();
        RepositoryService inline = new RepositoryService(sync.around(new InMemoryPersistenceProvider()))
                .withConformance(governs(new Recording()))
                .withConformancePolicy(ConformancePolicy.FLAG_EVERY_WRITER);
        VersionId s0 = start(inline);
        inline.commit(P, Branch.DEFAULT, s0, setName("orig", "first"), LOG, OWNER);

        assertTrue(sync.here() > baseline,
                "the synchronous posture resolves on the committing thread, so the comparison above is a real "
                        + "difference and not an artefact of counting nothing: " + sync.here() + " vs " + baseline);
    }

    @Test
    void aFindingStillReachesTheReport() {
        executor = Executors.newSingleThreadExecutor();
        Recording validator = new Recording();
        RepositoryService service = flagging(validator, executor);
        VersionId v0 = start(service);

        Version bad = service.commit(P, Branch.DEFAULT, v0, setName("orig", "bad"), LOG, OWNER);
        assertTrue(auditOf(service).awaitQuiet(Duration.ofSeconds(10)), "the audit never drained");

        List<ConformanceFinding> found = service.conformanceReport().of(P);
        assertEquals(1, found.size(), "the commit was accepted and nothing was recorded about it");
        assertEquals(bad.id(), found.get(0).version(),
                "a finding names the version, which is what makes it reproducible off-thread");
        assertEquals(OWNER, found.get(0).writer().owner(), "and the writer, which is the point of the report");
    }

    @Test
    void andACleanExaminationStillAdvancesTheWatermark() {
        executor = Executors.newSingleThreadExecutor();
        Recording validator = new Recording();
        RepositoryService service = flagging(validator, executor);
        VersionId v0 = start(service);

        Version v1 = service.commit(P, Branch.DEFAULT, v0, setName("orig", "first"), LOG, OWNER);
        assertTrue(auditOf(service).awaitQuiet(Duration.ofSeconds(10)), "the audit never drained");
        assertEquals(1, validator.full.get(), "the first commit has no proven base");

        service.commit(P, Branch.DEFAULT, v1.id(), setName("first", "second"), LOG, OWNER);
        assertTrue(auditOf(service).awaitQuiet(Duration.ofSeconds(10)), "the audit never drained");

        assertEquals(1, validator.incremental.get(),
                "the examiner proved v1 before the second commit was examined, so slice 4's incremental path "
                        + "still applies when the audit keeps up");
        assertEquals(1, validator.full.get());
    }

    // ---- the decision: what a report means when it trails the head -------------------------------------------

    @Test
    void aReportIsALowerBoundWhileTheBacklogIsNonEmpty() {
        executor = Executors.newSingleThreadExecutor();
        Recording validator = new Recording();
        CountDownLatch held = new CountDownLatch(1);
        validator.hold = held;
        RepositoryService service = flagging(validator, executor);
        VersionId v0 = start(service);

        service.commit(P, Branch.DEFAULT, v0, setName("orig", "bad"), LOG, OWNER);
        Version second = service.commit(P, Branch.DEFAULT, service.headOf(P, Branch.DEFAULT),
                setName("bad", "bad-again"), LOG, OWNER);

        // Two non-conformant commits are in, and the report is empty. Under the synchronous posture that would
        // have been the project's verdict; here it is only how far the audit has got, and the ONLY things that
        // say so are the backlog and the examined marker. This is the price of slice 5, stated as a test.
        assertTrue(service.conformanceReport().of(P).isEmpty(), "nothing can have been examined yet");
        assertEquals(0, service.conformanceReport().total(P));
        ConformanceAudit audit = auditOf(service);
        assertTrue(audit.backlog() >= 1, "and the backlog is what distinguishes clean from not-yet-looked");
        assertTrue(audit.examined(P).isEmpty(), "nothing has been examined, so there is no marker to compare");
        assertNotEquals(Optional.of(second.id()), audit.examined(P));

        held.countDown();
        assertTrue(audit.awaitQuiet(Duration.ofSeconds(10)), "the audit never drained");
        assertEquals(2, service.conformanceReport().total(P), "both are reported once the audit catches up");
        assertEquals(Optional.of(second.id()), audit.examined(P),
                "and the marker now names the head, which is the reading that makes a clean report a statement "
                        + "about the head rather than about an unknown prefix of its history");
        assertEquals(0, audit.backlog());
    }

    /**
     * A burst does <b>not</b> cost the incremental path, which is the opposite of what this slice was expected
     * to trade away.
     *
     * <p>The reasoning that said it would: the incremental path needs a base some validation has already proven,
     * the watermark is only advanced by a validation that has <em>finished</em>, and asynchrony is the decision
     * not to wait for one — so a burst of flagged commits should queue up behind an unproven base and each pay a
     * full validation. The test written for that failed, and it was the reasoning that was wrong. Because a
     * project's lane is drained in commit order by one examiner, examination <i>N</i> runs after
     * <i>N−1</i> has recorded its watermark, so <i>N−1</i> is exactly what proves <i>N</i>'s base. The chain
     * survives the queue.
     *
     * <p>It is worth a test rather than a note because it is load-bearing: if the lane were drained
     * concurrently, or in any order but commit order, this would silently become a full validation per commit —
     * which is a tenfold cost difference on a real model that no functional assertion would notice.
     */
    @Test
    void aBurstKeepsTheIncrementalPathBecauseEachExaminationProvesTheNextOnesBase() {
        executor = Executors.newSingleThreadExecutor();
        Recording validator = new Recording();
        CountDownLatch held = new CountDownLatch(1);
        validator.hold = held;
        RepositoryService service = flagging(validator, executor);
        VersionId head = start(service);

        // All three land before anything has been examined: the first is held at the gate, two queue behind it.
        head = service.commit(P, Branch.DEFAULT, head, setName("orig", "a"), LOG, OWNER).id();
        head = service.commit(P, Branch.DEFAULT, head, setName("a", "b"), LOG, OWNER).id();
        service.commit(P, Branch.DEFAULT, head, setName("b", "c"), LOG, OWNER);
        assertEquals(3, auditOf(service).backlog(), "nothing examined yet");
        held.countDown();
        assertTrue(auditOf(service).awaitQuiet(Duration.ofSeconds(10)), "the audit never drained");

        assertEquals(1, validator.full.get(),
                "only the first has no proven base, exactly as on the synchronous path");
        assertEquals(2, validator.incremental.get(),
                "and the other two go incremental, because the examination in front of each proved its base "
                        + "before moving on. Serialized, in-order draining is what buys this");
    }

    /**
     * Where the incremental path <em>is</em> lost: back-pressure, which examines out of order.
     *
     * <p>The inline fallback examines the newest version while older ones are still queued, so its own
     * predecessor is unproven and it validates fully — and if it comes back clean it advances the watermark past
     * the versions still waiting, whose predecessors then no longer match. One slow examiner therefore costs
     * more than the commits it could not keep up with, which is the real argument for sizing the executor rather
     * than enlarging the queue.
     */
    @Test
    void backPressureIsWhatCostsTheIncrementalPath() {
        List<Runnable> deferred = new CopyOnWriteArrayList<>();
        Recording validator = new Recording();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(governs(validator))
                .withConformancePolicy(ConformancePolicy.FLAG_EVERY_WRITER)
                .withAsyncConformanceAudit(deferred::add);
        VersionId head = start(service);

        for (int i = 0; i < ConformanceAudit.MAX_PENDING_PER_PROJECT; i++) {
            head = service.commit(P, Branch.DEFAULT, head, setName(i == 0 ? "orig" : "x" + (i - 1), "x" + i),
                    LOG, OWNER).id();
        }
        assertEquals(0, validator.full.get() + validator.incremental.get(), "nothing has been examined");

        // The queue is full, so this one is examined on the committing thread -- ahead of all 64 waiting ones.
        service.commit(P, Branch.DEFAULT, head, setName("x" + (ConformanceAudit.MAX_PENDING_PER_PROJECT - 1),
                "last"), LOG, OWNER);

        assertEquals(1, auditOf(service).backPressure());
        assertEquals(1, validator.full.get(),
                "its predecessor is one of the 64 nobody has looked at, so it validates the whole model");
        assertEquals(0, validator.incremental.get());
    }

    // ---- nothing is ever dropped -----------------------------------------------------------------------------

    @Test
    void aFullQueueExaminesOnTheCommittingThread() {
        // An executor that accepts the task and never runs it, so the lane fills and stays full.
        Recording validator = new Recording();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(governs(validator))
                .withConformancePolicy(ConformancePolicy.FLAG_EVERY_WRITER)
                .withAsyncConformanceAudit(task -> { });
        VersionId head = start(service);

        for (int i = 0; i < ConformanceAudit.MAX_PENDING_PER_PROJECT; i++) {
            head = service.commit(P, Branch.DEFAULT, head, setName(i == 0 ? "orig" : "bad", "bad"), LOG, OWNER)
                    .id();
        }
        ConformanceAudit audit = auditOf(service);
        assertEquals(ConformanceAudit.MAX_PENDING_PER_PROJECT, audit.backlog(), "the queue should be full");
        assertEquals(0, service.conformanceReport().total(P), "and nothing examined, since nothing ran");

        Version overflow = service.commit(P, Branch.DEFAULT, head, setName("bad", "bad"), LOG, OWNER);

        assertEquals(1, service.conformanceReport().total(P),
                "the commit past the queue examines its own version on the committing thread, which is exactly "
                        + "the synchronous posture: the degradation is a slower commit, never a version nobody "
                        + "looked at");
        assertEquals(overflow.id(), service.conformanceReport().of(P).get(0).version());
        assertEquals(1, audit.backPressure(), "and every fallback is counted, because a node permanently here "
                + "is a node whose audit is not actually asynchronous");
        assertEquals(ConformanceAudit.MAX_PENDING_PER_PROJECT, audit.backlog(),
                "the queued versions are still queued and the backlog still says so — nothing was dropped to "
                        + "make room");
    }

    @Test
    void anExecutorThatRefusesWorkExaminesInline() {
        Recording validator = new Recording();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(governs(validator))
                .withConformancePolicy(ConformancePolicy.FLAG_EVERY_WRITER)
                .withAsyncConformanceAudit(task -> {
                    throw new RejectedExecutionException("the pool is shut down");
                });
        VersionId v0 = start(service);

        Version bad = service.commit(P, Branch.DEFAULT, v0, setName("orig", "bad"), LOG, OWNER);

        assertEquals(1, service.conformanceReport().total(P),
                "a rejected task is examined on the calling thread rather than lost — the executor going away "
                        + "must not turn governance off");
        assertEquals(bad.id(), service.conformanceReport().of(P).get(0).version());
        assertEquals(0, auditOf(service).backlog(), "and the queue is drained rather than left holding it");
        assertEquals(1, auditOf(service).backPressure());
    }

    @Test
    void aClosedAuditSendsLaterCommitsBackToTheCommittingThread() {
        executor = Executors.newSingleThreadExecutor();
        Recording validator = new Recording();
        RepositoryService service = flagging(validator, executor);
        VersionId v0 = start(service);
        auditOf(service).close();

        Version bad = service.commit(P, Branch.DEFAULT, v0, setName("orig", "bad"), LOG, OWNER);

        assertEquals(1, service.conformanceReport().total(P),
                "governance keeps working while the executor is shut down by whoever supplied it");
        assertEquals(bad.id(), service.conformanceReport().of(P).get(0).version());
        assertEquals(1, auditOf(service).backPressure());
    }

    // ---- invariants the posture rests on ---------------------------------------------------------------------

    @Test
    void rejectIsNeverAsynchronous() {
        executor = Executors.newSingleThreadExecutor();
        Recording validator = new Recording();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(governs(validator))
                .withConformancePolicy(ConformancePolicy.REJECT_EVERY_WRITER)
                .withAsyncConformanceAudit(executor);
        VersionId v0 = start(service);

        assertThrows(ValidationException.class,
                () -> service.commit(P, Branch.DEFAULT, v0, setName("orig", "bad"), LOG, OWNER));

        assertEquals(v0, service.headOf(P, Branch.DEFAULT), "the refusal left no version behind");
        assertEquals(0, auditOf(service).audits(), "and the audit was not involved");
        assertEquals(0, auditOf(service).backlog(),
                "a refusal that arrives after the version exists is not a refusal, so REJECT cannot use an "
                        + "executor however one is attached");
    }

    @Test
    void aValidatorThatThrowsOffThreadCannotTakeACommitWithIt() {
        executor = Executors.newSingleThreadExecutor();
        Recording validator = new Recording();
        validator.throwing = true;
        PerformanceMetrics metrics = new PerformanceMetrics();
        RepositoryService service = flagging(validator, executor).withMetrics(metrics);
        VersionId v0 = start(service);

        Version v1 = service.commit(P, Branch.DEFAULT, v0, setName("orig", "bad"), LOG, OWNER);
        assertTrue(auditOf(service).awaitQuiet(Duration.ofSeconds(10)), "the audit never drained");

        assertEquals(v1.id(), service.headOf(P, Branch.DEFAULT), "the commit stands");
        assertEquals(1, metrics.conformanceValidatorFailures(),
                "a validator that always throws reports no violations and looks exactly like a conformant "
                        + "fleet, which is why it is counted apart");
        assertEquals(0, service.conformanceReport().total(P), "and nothing is claimed about the version");
        assertEquals(1, auditOf(service).audits(), "it was examined — unsuccessfully, which is not the same as "
                + "still pending, or the backlog would never reach zero");
    }

    @Test
    void anExaminationWhoseProjectWentAwayIsQuiet() {
        // A deferred executor rather than a blocked validator, because the two are not the same test: a
        // validator held at the gate has already resolved its state, so a later delete cannot affect its
        // verdict. What has to be exercised is an examination that STARTS after the project is gone.
        List<Runnable> deferred = new CopyOnWriteArrayList<>();
        Recording validator = new Recording();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(governs(validator))
                .withConformancePolicy(ConformancePolicy.FLAG_EVERY_WRITER)
                .withAsyncConformanceAudit(deferred::add);
        VersionId v0 = start(service);
        service.commit(P, Branch.DEFAULT, v0, setName("orig", "bad"), LOG, OWNER);
        assertEquals(1, auditOf(service).backlog(), "the examination is queued and has not run");

        service.deleteProject(P);
        deferred.forEach(Runnable::run);

        assertEquals(0, auditOf(service).backlog(), "the lane drained rather than wedging on a missing project");
        assertEquals(1, auditOf(service).audits(), "it was examined -- there was simply nothing there");
        assertEquals(0, service.conformanceReport().total(P),
                "there is nothing to report about a version that no longer exists, and nothing to prove. A "
                        + "project can be deleted, its governance withdrawn or its artifact replaced between the "
                        + "commit and the examination, and none of those is a statement about the version");
        assertEquals(0, validator.full.get() + validator.incremental.get(),
                "and the validator was never reached, so it cannot have been asked about a project that is gone");
    }

    @Test
    void examinationsForOneProjectDoNotInterleave() {
        executor = Executors.newFixedThreadPool(4);
        Recording validator = new Recording();
        validator.waitForASecondEntrant = true;
        RepositoryService service = flagging(validator, executor);
        VersionId head = start(service);
        for (int i = 0; i < 12; i++) {
            head = service.commit(P, Branch.DEFAULT, head, setName(i == 0 ? "orig" : "x" + (i - 1), "x" + i),
                    LOG, OWNER).id();
        }
        assertTrue(auditOf(service).awaitQuiet(Duration.ofSeconds(10)), "the audit never drained");

        assertEquals(12, auditOf(service).audits());
        assertEquals(1, validator.peakConcurrent.get(),
                "one project's examinations are serialized even on a four-thread pool: two of them racing could "
                        + "leave the conformance watermark naming the older version, and a finding stream out "
                        + "of commit order is harder to read than it needs to be");
    }

    @Test
    void theSynchronousPostureIsStillTheDefaultAndStillExaminesBeforeTheCommitReturns() {
        Recording validator = new Recording();
        RepositoryService service = flagging(validator, null);
        VersionId v0 = start(service);

        Version bad = service.commit(P, Branch.DEFAULT, v0, setName("orig", "bad"), LOG, OWNER);

        assertTrue(service.conformanceAudit().isEmpty(), "no audit unless one is attached");
        assertEquals(1, service.conformanceReport().total(P),
                "with nothing attached a report needs no qualification: every accepted version was examined by "
                        + "the time its commit returned");
        assertEquals(bad.id(), service.conformanceReport().of(P).get(0).version());
        assertFalse(validator.threads.isEmpty());
        assertEquals(Thread.currentThread().getName(), validator.threads.get(0),
                "and it was this thread that paid for it");
    }
}
