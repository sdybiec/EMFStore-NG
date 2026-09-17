package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Losing power <em>inside</em> a durable write sequence must not lose the user's uncommitted work.
 *
 * <h2>The window, and why nothing reached it before</h2>
 * {@link ProjectSpace} rewrites its whole log whenever the pending batch is reshaped — canonized before a commit,
 * shortened by an undo, or trimmed after a partial commit. That rewrite <em>was</em> destroy-then-rebuild:
 * truncate the log to zero and fsync it, then re-append the batch. Between those two the durable record of the
 * user's offline work was <b>empty on disk while it still existed only in memory</b>, which is the one state an
 * offline-first client must never be recoverable from. Measured before it was fixed: a power loss immediately
 * after the truncate recovered <b>zero</b> operations from a three-edit batch, on all three paths.
 *
 * <p>Nothing tested it because nothing could. The torture harness's crash axis calls {@code ProjectSpace.close()}
 * from a scheduler step — a clean shutdown, always between operations, never inside one — and
 * {@code DurabilityTest} models a crash the same way, plus a torn trailing record appended after the fact. Both
 * are faithful models of "the process ended". Neither is a model of "the machine stopped mid-write", so the
 * rewrite window was outside the reach of the suite rather than covered by it. {@link PowerLossLog} is the piece
 * that reaches it, by counting durable writes from the inside.
 *
 * <h2>What is asserted, and why it is the model and not the log</h2>
 * Every test here recovers and compares the <em>model</em>, not the operation list. How many operations encode an
 * edit is an implementation detail that canonization deliberately changes; whether the user's last edit is still
 * there afterwards is the contract. Asserting the encoding would make these tests fail on a legitimate change to
 * canonization and pass on a rewrite that silently dropped an operation whose effect was subsumed.
 */
class PowerLossDuringRewriteTest {

    private final ModelElementId book = ModelElementId.fromString("book");

    /** A durable space with three recorded edits, whose log is armable. */
    private ProjectSpace durableSpace(Path dir, PowerLossLog[] out) {
        InMemoryProject project = new InMemoryProject();
        ProjectSpace space = new ProjectSpace("p1", project, VersionId.of("v1"));
        PowerLossLog log = new PowerLossLog(new FilePendingLog(dir, true));
        out[0] = log;
        space.enableDurability(log); // disarmed: the fixture's own writes must not spend the fault
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.create(ModelElement.create(book, "Book"));
        recorder.setAttribute(book, "title", "EMF");
        recorder.setAttribute(book, "title", "EMF, 2nd ed");
        return space;
    }

    /** The title in a space recovered from {@code dir} onto an empty base, or a description of what was there instead. */
    private String recoveredTitle(Path dir) {
        return recoveredTitle(dir, new InMemoryProject());
    }

    /**
     * The title in a space recovered from {@code dir} onto {@code base}.
     *
     * <p>The base matters and is not always empty: recovery replays the pending log onto the base version's
     * snapshot, so a test that has trimmed a committed prefix has to supply the snapshot that commit produced.
     * Recovering such a log onto an empty project would report the user's work missing when it is merely being
     * replayed onto the wrong world — which is what this test did until the assertion was read properly.
     */
    private String recoveredTitle(Path dir, InMemoryProject base) {
        // Closed in a finally, and that is not tidiness: this helper is a read-only peek, so several tests call it
        // partway through and then keep working on the live space. A peek left open holds a second handle on
        // pending.log, and the next rewrite renames a replacement over that file — legal on Linux, refused on
        // Windows with AccessDeniedException from inside FilePendingLog. See OpenHandleHygieneTest.
        ProjectSpace recovered = ProjectSpace.recover(dir, base);
        try {
            InMemoryProject project = (InMemoryProject) recovered.project();
            ModelElement element = project.element(book);
            if (element == null) {
                return "GONE (" + recovered.pendingOperations().size() + " operation(s) recovered; the element the "
                        + "user created is not in the recovered model at all)";
            }
            return String.valueOf(element.getAttribute("title"));
        } finally {
            recovered.close();
        }
    }

    /**
     * Canonization before a commit: the batch is reshaped, so the log is rewritten. This is the ordinary
     * commit path, which makes it the most expensive place in the product to lose power.
     */
    @Test
    void powerLossWhileCanonizingKeepsTheRecordedWork(@TempDir Path dir) {
        PowerLossLog[] log = new PowerLossLog[1];
        ProjectSpace space = durableSpace(dir, log);

        log[0].arm(1); // the truncate lands; nothing after it does
        assertThrows(PowerLossLog.PowerLoss.class, space::canonizePending);
        assertTrue(log[0].lost(), "the fault must have fired inside the rewrite, or this proves nothing");

        assertEquals("EMF, 2nd ed", recoveredTitle(dir),
                "power was lost inside canonizePending's log rewrite, between the truncate and the re-append. "
                        + "The user's three offline edits were recorded and acknowledged; recovery must still "
                        + "find them. A rewrite that empties the durable log before writing its replacement has "
                        + "a window in which the only copy of that work is in memory.");
        space.close(); // the crashed space's handle, as a dead process's would be
    }

    /**
     * An undo that pops an entry rewrites the shortened batch. Undo is the most frequent reshaper of the log —
     * every pop of a non-final entry goes through the same destroy-then-rebuild.
     */
    @Test
    void powerLossWhileUndoingKeepsTheRestOfTheWork(@TempDir Path dir) {
        PowerLossLog[] log = new PowerLossLog[1];
        ProjectSpace space = durableSpace(dir, log);

        log[0].arm(1);
        assertThrows(PowerLossLog.PowerLoss.class,
                () -> space.dropLastRecorded(space.lastPending()));
        assertTrue(log[0].lost(), "the fault must have fired inside the rewrite, or this proves nothing");

        assertEquals("EMF", recoveredTitle(dir),
                "power was lost inside dropLastRecorded's log rewrite. The undo itself may or may not have "
                        + "survived — that is the user's own action and losing it is merely annoying — but the "
                        + "edits underneath it were never in question, and recovery must still find them.");
        space.close(); // the crashed space's handle, as a dead process's would be
    }

    /**
     * Trimming a committed prefix rewrites what remains. The worst of the three: the operations being re-appended
     * are exactly the ones the server does <em>not</em> have, so losing them loses the only copy.
     */
    @Test
    void powerLossWhileTrimmingACommittedPrefixKeepsTheUncommittedTail(@TempDir Path dir) {
        PowerLossLog[] log = new PowerLossLog[1];
        ProjectSpace space = durableSpace(dir, log);

        log[0].arm(1);
        assertThrows(PowerLossLog.PowerLoss.class, () -> space.clearCommitted(1)); // one op confirmed, two are not
        assertTrue(log[0].lost(), "the fault must have fired inside the rewrite, or this proves nothing");

        // The confirmed operation was the create, so the base version's snapshot is a project that already has
        // the element — that is what a real recovery would fetch and replay the remaining two edits onto.
        InMemoryProject committedBase = new InMemoryProject();
        committedBase.addElement(ModelElement.create(book, "Book"));
        assertEquals("EMF, 2nd ed", recoveredTitle(dir, committedBase),
                "power was lost inside clearCommitted's log rewrite, which is the window where the operations "
                        + "still being written are precisely the ones the server has not accepted. Everything "
                        + "dropped here is unrecoverable from anywhere.");
        space.close(); // the crashed space's handle, as a dead process's would be
    }

    /**
     * The other half of all-or-nothing: a loss that lands <em>before</em> the rewrite leaves the previous batch.
     *
     * <p>For a store that swaps atomically there is no third state. "During" collapses into before or after, and
     * both have to be an intact log — after is the three tests above, before is this one. Without it, an
     * implementation that simply deleted the log and reported success would satisfy the others: recovery would
     * find the reshaped batch when the rewrite ran, and nothing would ever check the case where it did not.
     */
    @Test
    void powerLossBeforeARewriteLeavesThePreviousBatchIntact(@TempDir Path dir) {
        PowerLossLog[] log = new PowerLossLog[1];
        ProjectSpace space = durableSpace(dir, log);

        log[0].armBefore(1); // the rewrite never happens at all
        assertThrows(PowerLossLog.PowerLoss.class, space::canonizePending);
        assertTrue(log[0].lost(), "the fault must have fired, or this proves nothing");

        assertEquals("EMF, 2nd ed", recoveredTitle(dir),
                "the reshape never reached the disk, so recovery must find exactly what was there before it — "
                        + "the un-canonized batch, whose model is identical");
        space.close(); // the crashed space's handle, as a dead process's would be
    }

    /**
     * A replacement file left behind by an earlier interrupted rewrite is ignored, not consulted.
     *
     * <p>The staged file is by definition the copy that never became authoritative: power was lost before it
     * could replace anything. Reading it would resurrect a batch the store never committed to, and leaving it in
     * place would let the next rewrite append to someone else's leftovers.
     */
    @Test
    void aLeftoverReplacementFromAnInterruptedRewriteIsIgnored(@TempDir Path dir) throws Exception {
        PowerLossLog[] log = new PowerLossLog[1];
        ProjectSpace space = durableSpace(dir, log);
        java.nio.file.Files.write(dir.resolve("pending.log.rewriting"), new byte[] {1, 2, 3, 4, 5});

        assertEquals("EMF, 2nd ed", recoveredTitle(dir), "recovery reads the log, never a staged replacement");

        space.canonizePending(); // must overwrite the leftover rather than trip over or extend it
        assertEquals("EMF, 2nd ed", recoveredTitle(dir), "and a later rewrite succeeds over the leftover");
        assertTrue(java.nio.file.Files.notExists(dir.resolve("pending.log.rewriting")),
                "the staged file must not survive a completed rewrite");
        space.close(); // the crashed space's handle, as a dead process's would be
    }

    /**
     * The live log is never emptied while its replacement is being written — observed from inside the rewrite.
     *
     * <h2>Why this test exists in addition to the ones above</h2>
     * {@link PowerLossLog} decorates the {@link PendingLog} <em>interface</em>, so it sees {@code rewrite} as one
     * call and can fail before or after it — but it cannot see inside an implementation of it. Measured, not
     * assumed: with {@link FilePendingLog}'s override removed so it inherits the non-atomic default, five of the
     * six tests here still passed, because the fault fires after the default's whole clear-then-append sequence
     * has run. The decorator can prove that {@code ProjectSpace} uses the seam; only something below the seam can
     * prove the seam's implementation keeps its promise.
     *
     * <p>So this observes the one thing atomicity means on a filesystem: at every instant during the rewrite,
     * {@code pending.log} still holds the outgoing batch. The probe rides the iteration of the batch being
     * written, which is the one place inside {@code rewrite} a test can stand without a production seam. Under
     * clear-then-append the live log has already been truncated to zero by the time the first operation is
     * handed over.
     *
     * <p>What no in-process test can observe is the fsync of the staged file before the rename — a lost page
     * cache needs a real power cut, not a JVM. That ordering is reasoned rather than measured, and it is stated
     * as such on {@code FilePendingLog.rewrite} rather than implied to be covered.
     */
    @Test
    void theLiveLogIsNeverEmptiedWhileItsReplacementIsWritten(@TempDir Path dir) throws Exception {
        FilePendingLog log = new FilePendingLog(dir, true);
        log.append(new com.humanfactor.emf.repository.operation.AttributeOperation(book, "title", null, "one"));
        log.append(new com.humanfactor.emf.repository.operation.AttributeOperation(book, "title", "one", "two"));
        long liveSizeBefore = java.nio.file.Files.size(dir.resolve("pending.log"));
        assertTrue(liveSizeBefore > 0, "fixture: the log must have content to lose");

        long[] observed = {-1};
        java.util.List<com.humanfactor.emf.repository.operation.AbstractOperation> replacement =
                new java.util.ArrayList<>(java.util.List.of(
                        new com.humanfactor.emf.repository.operation.AttributeOperation(book, "title", null, "three"))) {
                    @Override
                    public java.util.Iterator<com.humanfactor.emf.repository.operation.AbstractOperation> iterator() {
                        java.util.Iterator<com.humanfactor.emf.repository.operation.AbstractOperation> inner =
                                super.iterator();
                        return new java.util.Iterator<>() {
                            @Override public boolean hasNext() {
                                return inner.hasNext();
                            }

                            @Override public com.humanfactor.emf.repository.operation.AbstractOperation next() {
                                try { // the live log, as it stands part-way through the rewrite
                                    observed[0] = java.nio.file.Files.size(dir.resolve("pending.log"));
                                } catch (java.io.IOException e) {
                                    throw new java.io.UncheckedIOException(e);
                                }
                                return inner.next();
                            }
                        };
                    }
                };

        log.rewrite(replacement);
        log.close();

        assertEquals(liveSizeBefore, observed[0],
                "part-way through the rewrite the live pending.log had changed size. A rewrite that empties or "
                        + "grows the authoritative log while assembling its replacement has an instant at which a "
                        + "power loss leaves neither the old batch nor the new one — which is the whole failure "
                        + "this seam exists to prevent, and " + (observed[0] == 0 ? "it was truncated to zero"
                                : "it was at " + observed[0] + " bytes rather than " + liveSizeBefore));
    }

    /**
     * Anti-vacuity: with the fault disarmed, all three sequences run to completion and recovery finds the work.
     *
     * <p>Without this, a decorator that threw on its first call — or a fixture that never armed — would make the
     * three tests above pass by never reaching the code they are about.
     */
    @Test
    void withNoFaultTheSameSequencesRecoverExactly(@TempDir Path dir) {
        PowerLossLog[] log = new PowerLossLog[1];
        ProjectSpace space = durableSpace(dir, log);

        space.canonizePending();
        assertEquals("EMF, 2nd ed", recoveredTitle(dir), "canonization with no fault must preserve the model");
        assertTrue(log[0].writes() > 1, "the rewrite must actually have written; got " + log[0].writes());
        space.close(); // the crashed space's handle, as a dead process's would be
    }
}
