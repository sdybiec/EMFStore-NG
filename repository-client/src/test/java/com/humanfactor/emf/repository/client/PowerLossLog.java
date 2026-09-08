package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.nio.file.Path;
import java.util.List;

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

        PowerLoss(int afterWrites) {
            super("simulated power loss after " + afterWrites + " durable write(s)");
        }
    }

    private final PendingLog delegate;
    private int failAfter;  // 0 = disarmed
    private boolean before; // fail INSTEAD of the nth write rather than after it
    private int writes;
    private boolean lost;

    /** Wraps {@code delegate} <b>disarmed</b>: it behaves exactly like the delegate until {@link #arm} is called. */
    public PowerLossLog(PendingLog delegate) {
        this.delegate = delegate;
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
        return new PowerLossLog(new FilePendingLog(dir, syncEachRecord));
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
        aboutToWrite();
        delegate.append(operation);
        recordWrite();
    }

    @Override
    public void flush() {
        alive();
        aboutToWrite();
        delegate.flush();
        recordWrite();
    }

    @Override
    public void clear() {
        alive();
        aboutToWrite();
        delegate.clear();
        recordWrite();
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
        aboutToWrite();
        delegate.rewrite(operations);
        recordWrite();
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
        aboutToWrite();
        delegate.rebase(operations, projectId, baseVersion, commitToken);
        recordWrite();
    }

    @Override
    public void writeHeader(String projectId, VersionId baseVersion, String commitToken) {
        alive();
        aboutToWrite();
        delegate.writeHeader(projectId, baseVersion, commitToken);
        recordWrite();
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
            throw new PowerLoss(failAfter);
        }
    }

    /** Fails in place of the write that is about to happen, when armed with {@link #armBefore}. */
    private void aboutToWrite() {
        if (before && failAfter > 0 && writes + 1 >= failAfter) {
            lost = true;
            throw new PowerLoss(failAfter);
        }
    }

    private void recordWrite() {
        writes++;
        if (!before && failAfter > 0 && writes >= failAfter) {
            lost = true;
            throw new PowerLoss(failAfter);
        }
    }
}
