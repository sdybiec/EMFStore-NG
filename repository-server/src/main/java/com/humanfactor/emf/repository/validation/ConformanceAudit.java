package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.observability.ConformanceAuditSource;
import com.humanfactor.emf.repository.version.VersionId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runs {@link ConformancePosture#FLAG}'s validation <b>off the committing thread</b> (ADR 0019 slice 5) — the
 * thing that makes flagging cheap rather than merely non-refusing.
 *
 * <h2>What this is for</h2>
 * Under {@code FLAG} the validation happens after the version is appended, so no verdict it reaches can refuse
 * anything. But it ran on the committing thread and inside the per-project critical section, which means a
 * flagging server paid a resolve and a whole-model validation per commit and serialized every other writer on
 * the project behind it. {@code FLAG} removed the refusal and not the cost. Examining the version here removes
 * the cost too: the commit path under an attached audit resolves nothing, validates nothing and hashes nothing,
 * and the commit returns as soon as the append and the snapshot are done.
 *
 * <h2>It queues a version id, never a project</h2>
 * The one thing this must not do is hold state. A queue of resolved projects would be the memory shape this
 * repository has run out of heap over four times — 495 MB of commit tokens, 1.2 GB per governed commit, 285 MB
 * per history row — so what is queued is the four small things an examination needs to <em>find</em> its work
 * again: the project, the branch, the version and the writer. The examiner re-resolves the version when it runs.
 * That costs a resolve the synchronous path did not pay (it had the state in hand already), which is the trade:
 * the cost moves off the commit path and grows by one decode.
 *
 * <p>This is sound because a finding is <em>derived</em> — the same property {@link ConformanceReport} relies on
 * for not being durable. The version is in the history; re-validating it reproduces the verdict.
 *
 * <h2>Bounded, and back-pressure rather than loss</h2>
 * A queue per project, {@value #MAX_PENDING_PER_PROJECT} deep. When it is full, or when the executor refuses the
 * work, the examination runs on the <b>calling thread</b> instead — which is exactly the synchronous behaviour
 * this replaces, so the degradation is "slower commit", never "unexamined version". Nothing is ever dropped, and
 * every fallback is counted ({@link #backPressure()}) because a server permanently in back-pressure is a server
 * whose audit is not actually asynchronous and should be told so.
 *
 * <h2>One examination at a time per project, in commit order</h2>
 * The per-project lane is drained by a single task, so examinations do not interleave within a project. Two
 * reasons: the examiner writes the conformance watermark, and two examinations racing could leave it naming the
 * older version — correct, since a watermark that does not match simply forces a full validation, but wasteful.
 * And a finding stream out of commit order is harder to read than it needs to be. Different projects proceed
 * concurrently, as many as the executor allows.
 *
 * <h2>What a report means once this is attached</h2>
 * It becomes a <b>lower bound</b>. "No finding for version V" meant "V was examined and was clean"; it now means
 * "V was examined and was clean, or V has not been examined yet". A reader that needs the stronger statement
 * compares {@link #examined(String)} against the branch head, or waits for {@link #backlog()} to reach zero.
 * That is the price of asynchrony, it cannot be papered over, and it is the reason this is opt-in rather than
 * the default.
 *
 * <p>Thread-safe. The executor is the caller's to own, size and shut down — this class neither creates threads
 * nor outlives the one it was given, which is the same division {@code SoftConflictService} draws for the
 * integrity sweep.
 */
public final class ConformanceAudit implements ConformanceAuditSource, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(ConformanceAudit.class);

    /**
     * Versions one project may have waiting before a commit examines its own instead.
     *
     * <p>Sixty-four because the queue exists to absorb a burst, not to buffer a sustained overload: a writer
     * that stays this far ahead of the examiner is one the examiner will never catch, and letting it run
     * further ahead only widens the window in which the report is a lower bound. Past that the commit pays, and
     * paying is the signal.
     */
    public static final int MAX_PENDING_PER_PROJECT = 64;

    /** The work one queued version turns into. Implemented by the service; see {@code RepositoryService}. */
    @FunctionalInterface
    public interface Examination {

        /**
         * Examines the state at {@code version} and records what is wrong with it.
         *
         * <p>Expected to handle its own failures: it runs on a borrowed thread where an exception has nobody to
         * reach. One that escapes anyway is logged here and the lane carries on, because a single bad version
         * must not stop a project's audit.
         */
        void examine(String projectId, String branchName, VersionId version, WriterIdentity writer);
    }

    private record Pending(String branchName, VersionId version, WriterIdentity writer) {
    }

    /** One project's queue. Guarded by its own monitor; nothing here is read without holding it. */
    private static final class Lane {
        private final Deque<Pending> waiting = new ArrayDeque<>();
        /**
         * The version being examined right now, if any.
         *
         * <p>Separate from the queue because it must still count as pending. A version polled off {@code
         * waiting} and not yet examined is neither reported nor queued, so leaving it out would make a backlog
         * of zero mean "nothing waiting" when the whole point of the number is that it means "everything has
         * been looked at" — and a reader comparing a clean report against a zero backlog would conclude the
         * head is conformant while the validation that might say otherwise was still running.
         */
        private Pending inFlight;
        private boolean draining;
        private VersionId examined;

        /** Waiting plus in flight: what has not been examined yet. Caller holds this lane's monitor. */
        private int outstanding() {
            return waiting.size() + (inFlight == null ? 0 : 1);
        }
    }

    private final Executor executor;
    private final Examination examination;
    private final Map<String, Lane> lanes = new ConcurrentHashMap<>();
    private final AtomicLong audits = new AtomicLong();
    private final AtomicLong backPressure = new AtomicLong();
    private final Object quiet = new Object();
    private volatile boolean closed;

    public ConformanceAudit(Executor executor, Examination examination) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.examination = Objects.requireNonNull(examination, "examination");
    }

    /**
     * Queues {@code version} for examination, or declines it.
     *
     * @return {@code true} when the examination has been accepted (it will run, or already has, off this
     *     thread's critical path); {@code false} when the caller must examine the version itself, which is the
     *     bounded-queue and closed cases
     */
    public boolean submit(String projectId, String branchName, VersionId version, WriterIdentity writer) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(version, "version");
        if (closed) {
            // Not an error and not silent: a commit arriving during shutdown is examined by its own thread
            // rather than queued onto an executor that is going away.
            backPressure.incrementAndGet();
            return false;
        }
        Lane lane = lanes.computeIfAbsent(projectId, id -> new Lane());
        boolean drainIsMine;
        synchronized (lane) {
            if (lane.outstanding() >= MAX_PENDING_PER_PROJECT) {
                backPressure.incrementAndGet();
                return false; // the caller examines this one, on the committing thread, as the sync posture does
            }
            lane.waiting.addLast(new Pending(branchName, version, writer));
            drainIsMine = !lane.draining;
            if (drainIsMine) {
                lane.draining = true;
            }
        }
        if (!drainIsMine) {
            return true; // a drain is already running this lane and will reach it
        }
        try {
            executor.execute(() -> drain(projectId, lane));
        } catch (RejectedExecutionException refused) {
            // Drained here instead, including anything another thread queued behind us while we held no lock.
            // Returning false would leave those orphaned; the caller only knows about its own version.
            backPressure.incrementAndGet();
            drain(projectId, lane);
        }
        return true;
    }

    /** Examines this lane's queue to exhaustion, one version at a time, then releases it. */
    private void drain(String projectId, Lane lane) {
        while (true) {
            Pending next;
            synchronized (lane) {
                next = lane.waiting.pollFirst();
                if (next == null) {
                    lane.draining = false;
                    break;
                }
                lane.inFlight = next; // still outstanding, so the backlog still counts it
            }
            try {
                examination.examine(projectId, next.branchName(), next.version(), next.writer());
            } catch (RuntimeException escaped) {
                LOG.warn("conformance examination threw project={} version={}; the audit continues",
                        projectId, next.version().value(), escaped);
            } finally {
                // Marked examined whether or not it threw: the version has been looked at and is no longer
                // pending. A validator that failed is counted by the examination itself, and treating it as
                // still-pending would make the backlog never reach zero.
                synchronized (lane) {
                    lane.inFlight = null;
                    lane.examined = next.version();
                }
                audits.incrementAndGet();
                synchronized (quiet) {
                    quiet.notifyAll();
                }
            }
        }
        synchronized (quiet) {
            quiet.notifyAll();
        }
    }

    /** Versions accepted for {@code projectId} and not yet examined, including the one being examined now. */
    public long pending(String projectId) {
        Lane lane = lanes.get(projectId);
        if (lane == null) {
            return 0;
        }
        synchronized (lane) {
            return lane.outstanding();
        }
    }

    /**
     * The newest version of {@code projectId} this node has finished examining, or empty if none has been.
     *
     * <p>Compare it with a branch head to learn whether a clean report is a statement about the head or only
     * about the part of the history the audit has reached. Per node and in memory, like the report itself: after
     * a restart it is empty, and the conformance watermark (slice 4) is the durable version of the same answer —
     * which is also where an audit that wanted to catch up on a lost backlog would resume from.
     */
    public Optional<VersionId> examined(String projectId) {
        Lane lane = lanes.get(projectId);
        if (lane == null) {
            return Optional.empty();
        }
        synchronized (lane) {
            return Optional.ofNullable(lane.examined);
        }
    }

    @Override
    public long backlog() {
        long total = 0;
        for (Lane lane : lanes.values()) {
            synchronized (lane) {
                total += lane.outstanding();
            }
        }
        return total;
    }

    @Override
    public long audits() {
        return audits.get();
    }

    @Override
    public long backPressure() {
        return backPressure.get();
    }

    /**
     * Waits until nothing is queued, up to {@code timeout}.
     *
     * <p>For an orderly shutdown, and for a test that needs to assert on a finding the examiner has not recorded
     * yet. Returns whether the backlog reached zero — a caller that gets {@code false} has versions it accepted
     * and did not examine, and should say so rather than report a clean project.
     */
    public boolean awaitQuiet(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (quiet) {
            while (backlog() > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                try {
                    quiet.wait(Math.max(1, remaining / 1_000_000));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Stops accepting work. Commits after this examine their own versions on the committing thread, so
     * governance keeps working while the executor is shut down by whoever supplied it.
     *
     * <p>A remaining backlog is logged rather than discarded quietly: those versions were accepted and will not
     * be examined by this node, which is the difference between an audit that finished and one that stopped.
     */
    @Override
    public void close() {
        closed = true;
        long left = backlog();
        if (left > 0) {
            LOG.warn("conformance audit closed with {} version(s) unexamined; a clean report says nothing about "
                    + "them. The conformance watermark is where a catch-up would resume.", left);
        }
    }
}
