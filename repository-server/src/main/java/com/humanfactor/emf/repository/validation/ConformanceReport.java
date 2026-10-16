package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What a flagging server knows about the non-conformant commits it accepted (spec §14.1).
 *
 * <p><b>Bounded, and it says so.</b> A flagging server imposes no limit on how wrong a writer can
 * be, so the one thing this must not do is grow without one: a misconfigured client committing in a
 * loop would otherwise turn a detection feature into the memory exhaustion it exists to help
 * diagnose. It keeps the most recent {@value #KEPT} findings per project and <em>counts</em> the
 * rest, so {@link #total(String)} stays truthful while {@link #of(String)} stays bounded. The same
 * shape, and for the same reason, as the capped internal-error store Sonoteca's ADR 0018 §9
 * generalises.
 *
 * <p><b>In memory, per node, and deliberately not durable in this slice.</b> Durability means a
 * schema, and a schema for findings whose shape is new is the wrong thing to commit to first. What
 * makes that acceptable rather than merely cheap is that a finding is <em>derived</em>: it names a
 * version, the version is in the history, and re-validating that version reproduces the finding. An
 * embedder that wants findings to survive a restart installs a listener and writes them where it
 * keeps everything else — which is also how they reach a client, since nothing transports them yet.
 *
 * <p><b>Under an off-thread audit this is a lower bound.</b> With {@link ConformanceAudit} attached (ADR 0019
 * slice 5) the examination trails the commit, so the absence of a finding for a version means "examined and
 * clean" <em>or</em> "not examined yet". The audit's backlog is what tells those apart; nothing in here can. A
 * reader that needs a statement about a branch head compares {@code ConformanceAudit.examined} with it, or waits
 * for the backlog to drain.
 *
 * <p>Thread-safe. Commits to one project are serialized by the commit critical section, but
 * different projects are not, and a reader may be asking at any time.
 */
public final class ConformanceReport {

    /**
     * Findings kept per project before the oldest is dropped and only counted.
     *
     * <p>Fifty because the use is diagnosis rather than audit: the question a developer asks of this
     * is "what is wrong and who is sending it", and fifty examples answer it while a thousand only
     * cost more to hold. An embedder that needs every one installs a listener.
     */
    public static final int KEPT = 50;

    private final Clock clock;
    private final Map<String, Deque<ConformanceFinding>> kept = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> seen = new ConcurrentHashMap<>();
    private final List<Listener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Told about every finding as it is recorded, before the cap can drop it. */
    @FunctionalInterface
    public interface Listener {
        void onConformanceFinding(ConformanceFinding finding);
    }

    public ConformanceReport() {
        this(Clock.systemUTC());
    }

    /** As above, with the clock the findings are stamped from — a fixed one in a test. */
    public ConformanceReport(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Also hand every finding to {@code listener} as it is recorded.
     *
     * <p>Called after the version is appended — on the committing thread by default, or on the audit's
     * executor when one is attached ({@link ConformanceAudit}). A listener must assume neither: it may delay a
     * commit, or it may run on a thread the commit stopped waiting for long ago. One that throws would
     * otherwise escape into a commit that has already succeeded, or into a borrowed thread with nobody to catch
     * it. It therefore cannot: a throwing listener is swallowed, because the alternative is a detection feature
     * that breaks writes.
     */
    public ConformanceReport addListener(Listener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
        return this;
    }

    /** Records that {@code version} was accepted while violating its project's metamodel. */
    public ConformanceFinding record(String projectId, String branchName, VersionId version,
                                     WriterIdentity writer, List<Violation> violations) {
        ConformanceFinding finding = new ConformanceFinding(
                projectId, branchName, version, writer, violations, Instant.now(clock));
        Deque<ConformanceFinding> forProject = kept.computeIfAbsent(projectId, id -> new ArrayDeque<>());
        synchronized (forProject) {
            forProject.addLast(finding);
            while (forProject.size() > KEPT) {
                forProject.removeFirst();
            }
        }
        seen.computeIfAbsent(projectId, id -> new AtomicLong()).incrementAndGet();
        for (Listener listener : listeners) {
            try {
                listener.onConformanceFinding(finding);
            } catch (RuntimeException ignored) {
                // A listener cannot fail a commit that has already been appended. See addListener.
            }
        }
        return finding;
    }

    /** The findings held for {@code projectId}, oldest first, at most {@value #KEPT} of them. */
    public List<ConformanceFinding> of(String projectId) {
        Deque<ConformanceFinding> forProject = kept.get(projectId);
        if (forProject == null) {
            return List.of();
        }
        synchronized (forProject) {
            return List.copyOf(new ArrayList<>(forProject));
        }
    }

    /** Every non-conformant commit recorded for {@code projectId}, including the ones dropped. */
    public long total(String projectId) {
        AtomicLong count = seen.get(projectId);
        return count == null ? 0 : count.get();
    }

    /** How many findings were counted and not kept — {@code total - of().size()}. */
    public long dropped(String projectId) {
        return Math.max(0, total(projectId) - of(projectId).size());
    }

    /** The projects with at least one finding. */
    public Set<String> projects() {
        return Set.copyOf(seen.keySet());
    }
}
