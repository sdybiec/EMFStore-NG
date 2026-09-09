package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A durable write that is <em>refused</em> while the application keeps running — a full disk, a revoked quota, a
 * read-only volume — must not leave an edit the user can see and the disk will never remember.
 *
 * <h2>The half of the fault space every other durability test misses</h2>
 * Four fault axes exist across this suite and the torture harness, and all four are a variant of <b>something
 * stopped</b>: a client quitting between operations ({@code crashAndRecover}), a machine dying inside a write
 * sequence ({@link PowerLossLog}), a fleet node dying inside a commit ({@code DyingDataSource}), and an answer
 * that never came back ({@code LyingEndpoint}). In every one of them the process under test is gone or blocked at
 * the moment of the fault, so nothing observes the state the fault left behind — the next thing that runs is
 * recovery.
 *
 * <p>A refused write is the other half: the write fails, an exception comes back, and <b>the application carries
 * on</b>. It is the most ordinary durability fault a desktop client meets and the only one where the process
 * survives to hold an opinion about what happened. That makes it the only one that can produce a
 * <em>disagreement</em> between what the user is looking at and what is on disk, which is what this pins.
 *
 * <h2>What was measured before the fix</h2>
 * {@code ProjectSpace.record} added the operation to the pending list and then appended it to the log. With the
 * append refused, the probe that found this measured an in-memory batch of <b>4</b> operations against a durable
 * log of <b>3</b>. The user's editor showed the edit, {@code hasPendingOperations()} agreed it was there, and the
 * only notice that it was not saved was an exception thrown up through the command stack — after the model had
 * already been changed, so the edit stayed on screen contradicting it. Quit the application and the work was gone,
 * with no crash, no corruption, and nothing to recover from.
 *
 * <h2>The oracle</h2>
 * Not "the right number of operations" — how many operations encode an edit is an implementation detail. What is
 * asserted is that <b>the model the user is looking at is the model a restart would rebuild</b>, compared as a
 * canonical dump of every element, attribute and reference. That holds the contract without constraining the
 * encoding, and it fails in both directions: an edit kept in memory that the disk lacks, and an edit unwound from
 * memory that the disk kept.
 */
class FullDiskDuringRecordTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");

    /**
     * A log whose nth append is refused with an I/O error, after which it <b>keeps working</b>.
     *
     * <p>The difference from {@link PowerLossLog} is the whole subject and is deliberate in both directions: that
     * one fails <em>every</em> later call, because a machine that lost power does not come back mid-run, and this
     * one fails exactly one, because a disk that was full when the user pressed a key is very often not full when
     * they press the next one. A decorator that stayed broken could not produce the state under test here — an
     * application still in use, with one edit missing from its durable record and no other sign of it.
     */
    static final class FullDiskLog implements PendingLog {

        /** Raised in place of the refused append; the shape {@code DurablePendingLog} raises on a write error. */
        static UncheckedIOException diskFull() {
            return new UncheckedIOException(new java.io.IOException("No space left on device"));
        }

        private final PendingLog delegate;
        private int refuseOn;   // 0 = never
        private int appends;
        private boolean refused;

        FullDiskLog(PendingLog delegate) {
            this.delegate = delegate;
        }

        /**
         * Refuses the {@code appendsFromNow}-th append counted from this moment.
         *
         * <p>Counted from now, not from construction, for the reason {@link PowerLossLog#arm} gives: enabling
         * durability on a space is itself a burst of writes, so a decorator armed at construction spends its fault
         * on the fixture rather than on the edit under test.
         */
        void refuse(int appendsFromNow) {
            this.refuseOn = appends + appendsFromNow;
            this.refused = false;
        }

        /** Whether the refusal actually fired — so a walk can tell "survived it" from "never reached it". */
        boolean refused() {
            return refused;
        }

        @Override public void append(com.humanfactor.emf.repository.operation.AbstractOperation operation) {
            appends++;
            if (appends == refuseOn) {
                refused = true;
                throw diskFull();
            }
            delegate.append(operation);
        }
        @Override public void flush() { delegate.flush(); }
        @Override public void clear() { delegate.clear(); }
        @Override public void rewrite(List<com.humanfactor.emf.repository.operation.AbstractOperation> ops) {
            delegate.rewrite(ops);
        }
        @Override public void rebase(List<com.humanfactor.emf.repository.operation.AbstractOperation> ops,
                                     String projectId, VersionId baseVersion, String commitToken) {
            delegate.rebase(ops, projectId, baseVersion, commitToken);
        }
        @Override public void writeHeader(String projectId, VersionId baseVersion, String commitToken) {
            delegate.writeHeader(projectId, baseVersion, commitToken);
        }
        @Override public List<com.humanfactor.emf.repository.operation.AbstractOperation> readAll() {
            return delegate.readAll();
        }
        @Override public PendingLogHeader readHeader() { return delegate.readHeader(); }
        @Override public void close() { delegate.close(); }
    }

    /**
     * Every edit the user makes, in order, as calls on a recorder — the same script at every refusal point so the
     * only thing that varies across the walk is which write the disk declined.
     */
    private void script(ApiChangeRecorder recorder) {
        recorder.create(ModelElement.create(book, "Book"));
        recorder.setAttribute(book, "title", "EMF");
        recorder.create(ModelElement.create(author, "Author"));
        recorder.setAttribute(author, "name", "Steinberg");
        recorder.setAttribute(book, "title", "EMF, 2nd ed");
    }

    /**
     * A canonical dump of a whole project: every element, its type, its attributes and its references, all sorted.
     *
     * <p>Sorted because neither side's iteration order is part of the contract, and total because the interesting
     * failure is an edit that exists on one side only — a comparison narrowed to the attribute a test happens to
     * check would pass while a different one was lost.
     */
    private static String dump(Project project) {
        List<String> lines = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            lines.add(id + " :" + element.type()
                    + " attrs=" + new TreeMap<>(element.attributes())
                    + " refs=" + new TreeMap<>(element.allReferences()));
        }
        Collections.sort(lines);
        return String.join("\n", lines);
    }

    /** Runs the script against a durable space in {@code dir}, refusing the nth append; returns what memory holds. */
    private String runRefusing(Path dir, int nth, boolean[] firedOut) {
        InMemoryProject project = new InMemoryProject();
        ProjectSpace space = new ProjectSpace("p1", project, VersionId.of("v1"));
        FullDiskLog log = new FullDiskLog(new FilePendingLog(dir, true));
        space.enableDurability(log); // disarmed: the fixture's own writes must not spend the fault
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);

        log.refuse(nth);
        try {
            script(recorder);
        } catch (UncheckedIOException theDiskSaidNo) {
            // The user is told, and carries on with the application still running — which is the point.
        }
        firedOut[0] = log.refused();
        String inMemory = dump(space.project());
        space.flush();
        space.close();
        return inMemory;
    }

    /**
     * The invariant, walked across every point the disk could decline a write: what the user sees is what a restart
     * rebuilds.
     *
     * <p>Refusal points past the end of the script are the control — nothing is declined, and the two sides must
     * still agree, which is what stops this passing by making both sides equally empty.
     */
    @Test
    void whatTheUserCanSeeIsWhatTheDiskWillRemember(@TempDir Path root) throws Exception {
        int refusalsThatFired = 0;
        for (int nth = 1; nth <= 8; nth++) {
            Path dir = java.nio.file.Files.createDirectories(root.resolve("r" + nth));
            boolean[] fired = new boolean[1];
            String inMemory = runRefusing(dir, nth, fired);
            if (fired[0]) {
                refusalsThatFired++;
            }

            ProjectSpace recovered = ProjectSpace.recover(dir, new InMemoryProject());
            assertEquals(inMemory, dump(recovered.project()),
                    "the disk refused append " + nth + " and the application kept running, and what the user was "
                            + "left looking at is not what a restart rebuilds. An edit visible in the model and "
                            + "absent from the durable log is lost the moment the application closes — with no "
                            + "crash, nothing corrupt, and nothing to recover from. ProjectSpace.record must "
                            + "either get the operation onto the disk or leave it in neither place.");
            recovered.close(); // a peek left open holds pending.log; the next walk step renames over it
        }
        assertTrue(refusalsThatFired >= 5,
                "only " + refusalsThatFired + " of the 8 walked refusal points actually declined a write, so this "
                        + "walk is mostly asserting over runs where nothing was injected — the script records "
                        + "five top-level operations and the fixture is armed after durability is enabled, so the "
                        + "first five points should all fire");
    }

    /**
     * The refusal reaches the caller. Without this, "leave it in neither place" is satisfiable by dropping every
     * edit silently, which would pass the test above and be far worse than the defect it fixes.
     */
    @Test
    void theCallerIsToldTheWriteWasRefused(@TempDir Path dir) {
        InMemoryProject project = new InMemoryProject();
        ProjectSpace space = new ProjectSpace("p1", project, VersionId.of("v1"));
        FullDiskLog log = new FullDiskLog(new FilePendingLog(dir, true));
        space.enableDurability(log);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.create(ModelElement.create(book, "Book"));

        log.refuse(1);
        assertThrows(UncheckedIOException.class, () -> recorder.setAttribute(book, "title", "EMF"),
                "the refused durable write was swallowed, so the user's edit vanished from the model and nothing "
                        + "told them why — an edit silently undone is the same loss as an edit silently dropped");
        space.close();
    }

    /**
     * A refused write inside a composite unwinds the <em>whole</em> composite.
     *
     * <p>Worth its own case because the unwind is written as one operation and a composite is many user-visible
     * changes reaching the log as a single {@code CompositeOperation} — so a fix that reversed only the last
     * change would leave the rest of a multi-part edit stranded in the model, which is the original defect in a
     * smaller and much harder-to-spot form.
     */
    @Test
    void arefusedCompositeLeavesNoneOfItsPartsBehind(@TempDir Path dir) {
        InMemoryProject project = new InMemoryProject();
        ProjectSpace space = new ProjectSpace("p1", project, VersionId.of("v1"));
        FullDiskLog log = new FullDiskLog(new FilePendingLog(dir, true));
        space.enableDurability(log);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.create(ModelElement.create(book, "Book"));
        String before = dump(space.project());
        List<com.humanfactor.emf.repository.operation.AbstractOperation> pendingBefore = space.pendingOperations();

        log.refuse(1);
        space.beginComposite();
        recorder.setAttribute(book, "title", "EMF");
        recorder.create(ModelElement.create(author, "Author"));
        recorder.setAttribute(author, "name", "Steinberg");
        assertThrows(UncheckedIOException.class, space::endComposite);

        assertEquals(before, dump(space.project()),
                "the disk refused a three-part composite and parts of it stayed in the model. A composite is one "
                        + "operation to the log and one undoable action to the user, so a half-applied one is a "
                        + "state neither layer has a name for");
        assertEquals(pendingBefore, space.pendingOperations(),
                "the pending batch changed across a composite the disk refused, so a commit would send an "
                        + "operation that was never made durable. It must be exactly the batch it was before — "
                        + "not empty, because the create before the composite is legitimately pending and was "
                        + "written");
        space.close();
    }
}
