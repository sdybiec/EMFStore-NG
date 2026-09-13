package com.humanfactor.emf.repository.client.health;

import com.humanfactor.emf.repository.drift.DriftReport;
import com.humanfactor.emf.repository.drift.HistoryChainMismatch;
import com.humanfactor.emf.repository.drift.HistoryDivergence;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * What went wrong on this client, captured where it went wrong — options B and C of
 * {@code docs/design/client-diagnostics-and-metrics.md} §4: automatic, typed, deduplicated, bounded, in memory,
 * and persisted through an optional {@link IncidentSink} when an incident escapes.
 *
 * <h2>The gap this closes</h2>
 * The tree has over twenty named failure types — {@code NodeDrainingException} distinct from
 * {@code NodeOverloadedException}, {@code LockUnavailableException} carrying its remaining lease,
 * {@code CommitRejectedException}, {@code SyncNotConvergedException} — and until now <b>nothing recorded that one
 * was thrown</b>. The same was true of the incident-shaped results in the {@code drift} package: a
 * {@link DriftReport} holds both digests and the element-level first differences, and was handed to a policy and
 * dropped. They are first-class records here, which is the whole of what "first-class" means: an incident is kept
 * because it happened, not because an application remembered to wrap the call it happened in.
 *
 * <p><b>A diagnostic that must be switched on before the failure is not a first-failure capture.</b> That is the
 * difference between this and the Sync Trace, which records what the application chose to wrap and is the right
 * instrument for a developer reproducing something deliberately.
 *
 * <h2>Two bounds, two lifetimes, and saying which is on</h2>
 * In memory this keeps a bounded, deduplicated set that survives a support call and not a restart. Attach a
 * {@link IncidentSink} and incidents that <em>escape their retry envelope</em> are written out as well, which is
 * the case that actually matters — the failure on a machine nobody can reach, six hours ago.
 *
 * <p>Both can be off, and both can say so: {@link #isCapturing()} and {@link IncidentSink#isPersisting()} exist
 * because <em>nobody was looking</em> has to stay distinguishable from <em>nothing went wrong</em>. A diagnostics
 * subsystem that cannot tell those apart reproduces, inside itself, the failure it was built to detect.
 *
 * <h2>Bounded, and loud about its own bound</h2>
 * Deduplication collapses a storm to one record, so the bound is on <em>distinct</em> incidents rather than on
 * occurrences: a reconnect loop that throws ten thousand times is one row with a count of ten thousand. When the
 * ring is full the recorder keeps what it has and counts what it turned away in {@link #suppressed()}, rather than
 * evicting the oldest.
 *
 * <blockquote>Evicting the oldest would discard the first failure, which is the one the whole idea is named after.
 * A later distinct kind arriving after the bound is lost either way — what must not happen is losing it
 * <em>silently</em>, so the count of turned-away kinds is part of the snapshot.</blockquote>
 *
 * <h2>It cannot break what it is recording</h2>
 * Every entry point swallows its own failures. An FFDC path that throws while recording converts a diagnosable
 * error into a mystery, and the precedent is already in the tree: {@code NodeHealth.onDrain} swallows a throwing
 * hook after the others have run. Asserted, not intended — see {@code IncidentRecorderTest}.
 *
 * <p>Thread-safe: a client commits on one thread while a stream delivers on another, and both can fail.
 */
public final class IncidentRecorder {

    /** First-class kind for a state digest that disagreed with the server's. */
    public static final String MODEL_DRIFT = "ModelDrift";

    /** First-class kind for a history chain that disagreed at one version. */
    public static final String HISTORY_MISMATCH = "HistoryChainMismatch";

    /** First-class kind for a bisected history divergence — the update that introduced it. */
    public static final String HISTORY_DIVERGENCE = "HistoryDivergence";

    /**
     * A recorder that records nothing and says so.
     *
     * <p>The null object rather than a nullable field, so every call site is a plain call and no caller has to
     * remember a check. Its {@link #isCapturing()} is false, which is the answer an application needs before it
     * reports "no incidents" to a user.
     */
    public static final IncidentRecorder OFF = new IncidentRecorder(0, System::currentTimeMillis);

    /** Distinct incidents kept by default. Large enough that a real fault variety fits; small enough to bound. */
    public static final int DEFAULT_CAPACITY = 64;

    /** Summaries longer than this are truncated: a record is an index into a problem, not the problem's text. */
    private static final int MAX_SUMMARY = 400;

    private final int capacity;
    private final LongSupplier clock;
    private volatile IncidentSink sink = IncidentSink.NONE;
    private final Map<String, IncidentRecord> byKey = new LinkedHashMap<>();
    private final Set<String> turnedAway = new LinkedHashSet<>();
    private long total;

    public IncidentRecorder() {
        this(DEFAULT_CAPACITY, System::currentTimeMillis);
    }

    public IncidentRecorder(int capacity) {
        this(capacity, System::currentTimeMillis);
    }

    /** For tests: a clock that does not depend on wall time, so first/last assertions are deterministic. */
    public IncidentRecorder(int capacity, LongSupplier clock) {
        this.capacity = Math.max(0, capacity);
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    /**
     * Persists escaped incidents to {@code sink}.
     *
     * <p>Optional and off by default. Without one this is option B of that note — memory only, surviving a support
     * call but not a restart. With one it is option C, and the restart is the case that actually matters.
     */
    public IncidentRecorder withSink(IncidentSink sink) {
        this.sink = sink == null ? IncidentSink.NONE : sink;
        return this;
    }

    /** Where escaped incidents are persisted. Never null — {@link IncidentSink#NONE} when persistence is off. */
    public IncidentSink sink() {
        return sink;
    }

    /** Whether this recorder is keeping anything. False for {@link #OFF}. */
    public boolean isCapturing() {
        return capacity > 0;
    }

    /**
     * Records that {@code thrown} was thrown at {@code site}.
     *
     * <p>The kind is the throwable's simple name, which is what makes the typed exceptions worth having: a record
     * saying {@code NodeOverloadedException} carries an instruction ("wait here") that {@code NodeDrainingException}
     * ("leave this node") does not, and a capture that flattened both to "503" would lose the only thing that makes
     * the distinction worth carrying on the wire.
     */
    public void recordThrown(String site, Throwable thrown) {
        if (thrown == null) {
            return;
        }
        // Both reads are inside the guard. The first version called getMessage() in the argument list, which is
        // evaluated BEFORE the guarded call is entered -- so a throwable with a hostile getMessage() escaped from
        // the recorder and broke the caller at exactly the moment the caller was already failing. A test caught
        // it; the argument list is not inside the try, however much it looks like it is.
        try {
            record(thrown.getClass().getSimpleName(), site, thrown.getMessage(), Map.of());
        } catch (RuntimeException | Error hostileThrowable) {
            record(thrown.getClass().getSimpleName(), site, "(the throwable's message could not be read)",
                    Map.of());
        }
    }

    /**
     * Records a state digest that disagreed with the server's.
     *
     * <p>The digests and the <em>number</em> of element differences, never the differences themselves: that list
     * holds {@code expected = …} and {@code actual = …} values, which is model content and does not belong in a
     * diagnostic that outlives the operation.
     */
    public void recordDrift(DriftReport report) {
        if (report == null) {
            return;
        }
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("project", String.valueOf(report.projectId()));
        facts.put("version", report.version() == null ? "(none)" : report.version().value());
        facts.put("serverDigest", String.valueOf(report.expected()));
        facts.put("localDigest", String.valueOf(report.actual()));
        facts.put("differingElements", String.valueOf(report.differences().size()));
        // An escape: drift is not retried into success. By the time a digest disagrees, the comparison is over.
        escaped(MODEL_DRIFT, "drift-check",
                "the local replica's digest disagrees with the server's for this version", facts);
    }

    /** Records a history chain that disagreed at one version — a different repair from drift, so a different kind. */
    public void recordHistoryMismatch(HistoryChainMismatch mismatch) {
        if (mismatch == null) {
            return;
        }
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("project", String.valueOf(mismatch.projectId()));
        facts.put("version", mismatch.version() == null ? "(none)" : mismatch.version().value());
        facts.put("serverChain", String.valueOf(mismatch.expected()));
        facts.put("clientChain", String.valueOf(mismatch.actual()));
        escaped(HISTORY_MISMATCH, "history-check",
                "the folded history chain disagrees with the server's at this version", facts);
    }

    /**
     * Records a bisected divergence — the span the search narrowed to, and what it cost.
     *
     * <p>{@code roundTrips} is kept because the bisection's log(n) claim is only observable if somebody records it,
     * and because a divergence found in three calls and one found in thirty are different stories about the
     * history.
     */
    public void recordHistoryDivergence(HistoryDivergence divergence) {
        if (divergence == null) {
            return;
        }
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("project", String.valueOf(divergence.projectId()));
        facts.put("lastAgreed", divergence.isBounded() ? divergence.lastAgreed().value() : "(before the window)");
        facts.put("firstDisagreed",
                divergence.firstDisagreed() == null ? "(none)" : divergence.firstDisagreed().value());
        facts.put("roundTrips", String.valueOf(divergence.roundTrips()));
        escaped(HISTORY_DIVERGENCE, "history-bisect",
                "the history diverged inside this span", facts);
    }

    /**
     * Records an incident directly.
     *
     * <p>Swallows everything, including its own argument handling: the contract is that recording an incident can
     * never be the reason a caller fails.
     */
    public void record(String kind, String site, String summary, Map<String, String> facts) {
        store(kind, site, summary, facts);
    }

    /**
     * Records an incident <b>and persists it</b>, because it left the retry envelope.
     *
     * <p>This is the distinction that separates this from a classic first-failure capture, and it is a property of
     * this system rather than a detail. {@code SyncRetry}, the SSE reconnect loop and the load-shed 503 path all
     * mean a <em>correct</em> client throws and recovers routinely: <b>capture at every throw and the record fills
     * with successful retries; capture only where an exception finally surfaces and the throw-site context is
     * already gone.</b>
     *
     * <p>So both happen. Every throw is {@link #record}ed in memory with its detail; only an escape is written out
     * — and what gets written carries the occurrence count, so <em>failed immediately</em> and <em>failed after
     * seven retries</em> arrive as different records rather than as the same line twice.
     */
    public void escaped(String kind, String site, String summary, Map<String, String> facts) {
        IncidentRecord stored = store(kind, site, summary, facts);
        if (stored == null) {
            return;
        }
        try {
            sink.write(stored);
        } catch (RuntimeException | Error sinkFailed) {
            // Same rule as the recorder's: the diagnostic never becomes the failure.
            return;
        }
    }

    private IncidentRecord store(String kind, String site, String summary, Map<String, String> facts) {
        try {
            if (!isCapturing()) {
                return null;
            }
            String safeKind = kind == null ? "Unknown" : kind;
            String safeSite = site == null ? "(unknown)" : site;
            String safeSummary = trim(summary == null ? "(no message)" : summary);
            String key = safeKind + '|' + safeSite + '|' + normalise(safeSummary);
            long now = clock.getAsLong();

            synchronized (this) {
                total++;
                IncidentRecord seen = byKey.get(key);
                if (seen != null) {
                    IncidentRecord again = seen.seenAgain(now);
                    byKey.put(key, again);
                    return again;
                }
                if (byKey.size() >= capacity) {
                    turnedAway.add(key);
                    // Returned rather than null so an escape past the bound is still persisted: the bound is on
                    // what is held in memory, and refusing to write the one incident that actually escaped would
                    // be the bound eating the thing it exists to make room for.
                    return new IncidentRecord(safeKind, safeSite, safeSummary, facts, now, now, 1);
                }
                IncidentRecord fresh = new IncidentRecord(safeKind, safeSite, safeSummary, facts, now, now, 1);
                byKey.put(key, fresh);
                return fresh;
            }
        } catch (RuntimeException | Error recordingFailed) {
            // Deliberately swallowed, and deliberately not logged: a capture that can destroy the failure it is
            // capturing is worse than no capture, and this module has no logger to complain to by design.
            return null;
        }
    }

    /** The incidents, in the order they were first seen — the first failure first. */
    public synchronized List<IncidentRecord> incidents() {
        return List.copyOf(new ArrayList<>(byKey.values()));
    }

    /** How many distinct incidents are being kept. */
    public synchronized int distinct() {
        return byKey.size();
    }

    /** How many incidents have been recorded in total, including repeats of ones already held. */
    public synchronized long total() {
        return total;
    }

    /**
     * How many <em>distinct</em> incidents the bound turned away.
     *
     * <p>Above zero means this recorder is no longer a complete list of what has gone wrong, and a reader has to
     * be told that rather than left to assume the list is everything.
     */
    public synchronized int suppressed() {
        return turnedAway.size();
    }

    /** Forgets everything. For an application that has exported a bundle and wants a clean window. */
    public synchronized void clear() {
        byKey.clear();
        turnedAway.clear();
        total = 0;
    }

    /**
     * The dedup key's message, with the parts that vary between occurrences removed.
     *
     * <p>Without this, deduplication does not happen: {@code no such version: v41} and {@code no such version: v42}
     * are the same incident and would take two rows each, filling a bounded ring with one fault. Digest-shaped runs
     * go first because they contain digits and would otherwise be half-collapsed into something unreadable.
     */
    static String normalise(String message) {
        // Token-level, not character-level. The first version replaced digit runs and long hex runs separately,
        // which left `v41` and `sha256:9f2b1c8ad4` as two different keys for one fault -- a version id can be
        // either shape in this system, so the same failure took two rows and a bounded ring filled twice as fast.
        //
        // The rule is now one sentence: A TOKEN CONTAINING A DIGIT IS AN IDENTIFIER. Words never contain digits,
        // so prose survives intact and only the varying parts collapse.
        StringBuilder out = new StringBuilder(message.length());
        for (String token : message.split(" ", -1)) {
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(hasDigit(token) ? "#" : token);
        }
        return out.toString();
    }

    private static boolean hasDigit(String token) {
        for (int i = 0; i < token.length(); i++) {
            if (Character.isDigit(token.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static String trim(String summary) {
        String oneLine = summary.replace('\n', ' ').replace('\r', ' ').trim();
        return oneLine.length() <= MAX_SUMMARY ? oneLine : oneLine.substring(0, MAX_SUMMARY) + "…";
    }
}
