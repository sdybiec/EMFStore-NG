package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A {@link PendingLog} that stops existing after the <em>n</em>th durable write — a power loss, not a shutdown.
 *
 * <h2>Why the existing crash model cannot reach what this reaches</h2>
 * The torture harness has a crash axis, and {@code ClientActor.crashAndRecover} implements it by calling
 * {@code ProjectSpace.close()} and recovering: a clean close, invoked from a scheduler step, so it always lands
 * <em>between</em> logical operations. That is a faithful model of "the application quit" and no model at all of
 * "the power went out", because every durable write sequence has already run to completion by the time it fires.
 *
 * <p>The sequences are where the integrity questions live. {@code ProjectSpace.rewriteLog} truncates the log to
 * zero, fsyncs, and only then re-appends the pending batch; the header and the log are two files written by two
 * calls with no atomicity between them. A crash cannot be scheduled into either window from outside, so this
 * decorator schedules it from inside, counting the writes as they go past.
 *
 * <h2>What "after the nth write" means, exactly</h2>
 * The delegate call happens <b>first</b> and then the failure is raised, so write <em>n</em> reached the disk and
 * write <em>n+1</em> never will. That is the shape of a power loss, and it is the interesting direction: with
 * {@code n = 1} across a {@code rewriteLog}, the truncate has landed and none of the re-appends have.
 *
 * <p>Once tripped it stays tripped: <b>every</b> later call throws, including reads. A decorator that failed once
 * and then carried on would model a process that survived, which is the thing being ruled out — and would let a
 * loop like {@code rewriteLog}'s re-append the rest of the batch, quietly repairing the damage under test.
 *
 * <p>Counted writes are the four that change durable state: {@code append}, {@code clear}, {@code writeHeader} and
 * {@code flush}. {@code readAll} and {@code readHeader} are not counted — nothing is at stake in a read — but they
 * do throw after the trip, because the process is gone.
 */
public final class PowerLossLog implements PendingLog {

    /** Raised in place of any log operation once the simulated power loss has occurred. */
    public static final class PowerLoss extends RuntimeException {

        private static final long serialVersionUID = 1L;

        PowerLoss(int afterWrites, List<String> trace) {
            super("simulated power loss after " + afterWrites + " durable write(s)"
                    + (trace.isEmpty() ? "" : "; durable write sequence so far:\n  " + String.join("\n  ", trace)));
        }
    }

    /**
     * Every durable write and every simulated cut, per durability directory, accumulated ACROSS INCARNATIONS.
     *
     * <h2>Why this is static, which is not the usual excuse</h2>
     * A power cut discards the {@code ProjectSpace} and its log; the harness rebuilds both from the directory.
     * So the one object that could hold a per-actor trace is exactly the object the fault destroys, and an
     * instance field would reset at the moment the interesting part begins. Keying on the directory follows the
     * actor rather than the object, which is what makes a sequence spanning a restart readable at all.
     *
     * <p>Test-only, and the torture harness runs one scenario per thread, so the map is guarded for safety rather
     * than for contention. {@link #clearTrace} exists because a soak runs thirty scenarios through the same
     * directories and an uncleared trace would answer with somebody else's run.
     */
    private static final Map<String, List<String>> TRACES = new ConcurrentHashMap<>();

    private final PendingLog delegate;
    private final String traceKey;
    private int failAfter;  // 0 = disarmed
    private boolean before; // fail INSTEAD of the nth write rather than after it
    private int writes;
    private boolean lost;

    /** Wraps {@code delegate} <b>disarmed</b>: it behaves exactly like the delegate until {@link #arm} is called. */
    public PowerLossLog(PendingLog delegate) {
        this(delegate, null);
    }

    private PowerLossLog(PendingLog delegate, Path dir) {
        this.delegate = delegate;
        this.traceKey = dir == null ? null : dir.toString();
    }

    /** The durable writes and cuts recorded for {@code dir}, oldest first, across every incarnation of its log. */
    public static List<String> trace(Path dir) {
        return List.copyOf(TRACES.getOrDefault(dir.toString(), List.of()));
    }

    /** Forgets {@code dir}'s trace — call between scenarios, or a soak reads the previous one's sequence. */
    public static void clearTrace(Path dir) {
        TRACES.remove(dir.toString());
    }

    /** Forgets every trace. */
    public static void clearTraces() {
        TRACES.clear();
    }

    /** Appends one line to this log's trace, if it is tracing. */
    private void note(String line) {
        if (traceKey != null) {
            TRACES.computeIfAbsent(traceKey, k -> Collections.synchronizedList(new ArrayList<>())).add(line);
        }
    }

    /** The trace lines for this log's directory — what a PowerLoss message carries. */
    private List<String> myTrace() {
        return traceKey == null ? List.of() : List.copyOf(TRACES.getOrDefault(traceKey, List.of()));
    }

    /**
     * The default filesystem log under {@code dir}, wrapped and disarmed — the entry the torture harness uses.
     *
     * <h2>Why this factory exists here rather than a public one in main</h2>
     * {@link FilePendingLog} is package-private, so nothing outside this package can build the real log in order to
     * wrap it. Publishing a factory from production code would widen the API for a test's benefit; this class is
     * already in the package, so it can hand out the wrapped log without changing what ships. That is also why the
     * module publishes a test-jar: the fault model is one definition, consumed by the harness, rather than a second
     * copy that drifts.
     *
     * @param syncEachRecord the fsync policy, matching {@code ProjectSpace.DurabilityMode.SYNC_EACH} when true
     */
    public static PowerLossLog overFilesystem(Path dir, boolean syncEachRecord) {
        return new PowerLossLog(new FilePendingLog(dir, syncEachRecord), dir);
    }

    /**
     * Arms the loss for the {@code writesFromNow}-th durable write counted from this moment.
     *
     * <p>Arming separately is what makes the interesting windows reachable at all. Enabling durability on a space
     * is itself a burst of writes — a header, a truncate, an append per already-pending operation, a flush — so a
     * decorator armed at construction spends its fault on the fixture instead of on the thing under test. Set the
     * space up disarmed, arm immediately before the call being tortured, and the count means what it reads as.
     *
     * @param writesFromNow 1 means "the next write lands, then the machine dies"
     */
    public void arm(int writesFromNow) {
        this.failAfter = writesFromNow;
        this.before = false;
        this.writes = 0;
        this.lost = false;
    }

    /**
     * Arms the loss so the {@code writesFromNow}-th durable write never happens at all.
     *
     * <p>The other half of an all-or-nothing contract. For a store that swaps atomically, "power was lost during
     * the write" is not a third state — it collapses into <em>before</em> or <em>after</em>, and the contract is
     * that both are intact logs. {@link #arm} tests the after; this tests the before, where the previous contents
     * must survive untouched.
     */
    public void armBefore(int writesFromNow) {
        this.failAfter = writesFromNow;
        this.before = true;
        this.writes = 0;
        this.lost = false;
    }

    /** How many durable writes have been made; the count a test scans when it does not know the sequence length. */
    public int writes() {
        return writes;
    }

    /** Whether the loss has been triggered — so a test can assert it reached the window rather than missing it. */
    public boolean lost() {
        return lost;
    }

    @Override
    public void append(AbstractOperation operation) {
        alive();
        aboutToWrite("append");
        delegate.append(operation);
        recordWrite("append " + operation);
    }

    @Override
    public void flush() {
        alive();
        aboutToWrite("flush");
        delegate.flush();
        recordWrite("flush");
    }

    @Override
    public void clear() {
        alive();
        aboutToWrite("clear");
        delegate.clear();
        recordWrite("clear (pending log emptied)");
    }

    /**
     * Forwarded to the delegate, and counted as <b>one</b> durable write — which is the whole point.
     *
     * <p>Not overriding this was a real mistake while building these tests, and an instructive one: {@link PendingLog}
     * gives {@code rewrite} a default body of clear-then-append, so an un-overriding decorator silently runs the
     * <em>default</em> against itself and the delegate's own implementation is never called. The tests then measured
     * the default rather than {@link FilePendingLog}, and kept reporting the defect after it was fixed. A decorator
     * over an interface with default methods has to forward every one of them or it is quietly testing the interface.
     *
     * <p>Counting it as one write is not bookkeeping either — it is the assertion. If the store's rewrite is
     * atomic, there is exactly one instant at which the log changes, so exactly one place a power loss can land.
     * A store that does it as clear-then-append shows up here as several writes, and a fault armed for the first
     * one lands between them.
     */
    @Override
    public void rewrite(List<AbstractOperation> operations) {
        alive();
        aboutToWrite("rewrite");
        delegate.rewrite(operations);
        recordWrite("rewrite to " + operations.size() + " op(s)");
    }

    /**
     * Forwarded, and counted as <b>one</b> durable write — which is a claim about {@link FilePendingLog}, not a
     * convenience.
     *
     * <p>A rebase changes the batch and the base version together, and {@code FilePendingLog} makes that one
     * atomic instant by writing the base inside the file its rename swaps. There is therefore exactly one place a
     * power loss can land, and counting one write says so. The header sidecar it writes afterwards is outside the
     * atomic step deliberately: a loss there leaves the stamp answering for the base, which recovers correctly, so
     * it is not a state worth arming into.
     *
     * <p>Forwarding it at all is the point made on {@link #rewrite}, and it caught this class out a second time.
     * Left unforwarded, {@link PendingLog}'s default ran against this decorator, which split the pair back into two
     * counted writes — and the soak that had gone green under a hand-collapsed probe measured 7 failures in 30
     * again, looking exactly like a fix that did not work. A decorator over an interface with default methods has
     * to forward every one of them, including the ones added after it was written.
     */
    @Override
    public void rebase(List<AbstractOperation> operations, String projectId, VersionId baseVersion,
                       String commitToken) {
        alive();
        aboutToWrite("rebase");
        delegate.rebase(operations, projectId, baseVersion, commitToken);
        recordWrite("rebase to " + operations.size() + " op(s), base=" + baseVersion
                + ", token=" + shortToken(commitToken));
    }

    @Override
    public void writeHeader(String projectId, VersionId baseVersion, String commitToken) {
        alive();
        aboutToWrite("writeHeader");
        delegate.writeHeader(projectId, baseVersion, commitToken);
        recordWrite("writeHeader base=" + baseVersion + ", token=" + shortToken(commitToken));
    }

    @Override
    public List<AbstractOperation> readAll() {
        alive();
        return delegate.readAll();
    }

    @Override
    public PendingLogHeader readHeader() {
        alive();
        return delegate.readHeader();
    }

    /**
     * Closes the delegate even after the loss, because the file handle is this JVM's and the test still has to
     * reopen the directory. A real power loss needs no close; a test pretending to be one does.
     */
    @Override
    public void close() {
        delegate.close();
    }

    private void alive() {
        if (lost) {
            throw new PowerLoss(failAfter, myTrace());
        }
    }

    /** Fails in place of the write that is about to happen, when armed with {@link #armBefore}. */
    private void aboutToWrite(String what) {
        if (before && failAfter > 0 && writes + 1 >= failAfter) {
            lost = true;
            note("== POWER LOSS instead of write " + (writes + 1) + " (" + what + ") ==");
            throw new PowerLoss(failAfter, myTrace());
        }
    }

    /**
     * The token as the trace shows it: enough to tell one from another and from absent, without the noise of a
     * full UUID on every line. <b>{@code none} is the interesting value</b> — a header written with no token is
     * the state a recovered client cannot de-duplicate from, so it is what a reader of this trace is looking for.
     */
    private static String shortToken(String commitToken) {
        if (commitToken == null || commitToken.isEmpty()) {
            return "none";
        }
        return commitToken.length() <= 8 ? commitToken : commitToken.substring(0, 8) + "…";
    }

    private void recordWrite(String what) {
        writes++;
        note(writes + ". " + what);
        if (!before && failAfter > 0 && writes >= failAfter) {
            lost = true;
            note("== POWER LOSS after write " + writes + " (" + what + ") ==");
            throw new PowerLoss(failAfter, myTrace());
        }
    }
}
