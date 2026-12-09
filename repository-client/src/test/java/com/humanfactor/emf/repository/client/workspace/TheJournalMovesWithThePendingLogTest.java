package com.humanfactor.emf.repository.client.workspace;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.UnreadablePendingLogStampException;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The journaled form of {@link TheBaseSnapshotMovesWithThePendingLogTest}: a move of the base staged as the delta that
 * made it, and every place a power loss can land around it.
 *
 * <p>The protocol, in the order it reaches the disk: <b>append</b> the journal entry ({@code v1 → v2}: the incoming
 * span, the batch's digest, the token) and force it; rename the new log in, its <b>stamp</b> naming {@code v2}; write
 * the <b>sidecar</b>; <b>retire</b> the stamp. There is nothing to promote — the entry is the stage, and the log naming
 * its version is what commits it. The checkpoint in {@code state.snap} is not touched at all, which is the point.
 */
class TheJournalMovesWithThePendingLogTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final VersionId V1 = VersionId.of("v1");
    private static final VersionId V2 = VersionId.of("v2");
    private static final String[] FILES = {"pending.log", "header", "state.snap", SnapshotJournal.FILE};
    private static final AbstractOperation THEIRS = new AttributeOperation(BOOK, "title", "orig", "theirs");

    @TempDir Path root;
    private FilesystemWorkspaceStore store;
    private ProjectSpaceHandle handle;
    private Path dir;
    private final Map<String, byte[]> before = new HashMap<>();
    private final Map<String, byte[]> after = new HashMap<>();
    private String token;

    private static Project titled(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    /** A replica at v1 with one local edit and a token in flight, rebased onto v2 by a merge, the move journaled. */
    @BeforeEach
    void rebaseOnce() throws IOException {
        store = new FilesystemWorkspaceStore(root);
        String slot = store.projectSlot("p", "local");
        dir = Path.of(slot);
        handle = new ProjectSpaceHandle("p", "local", new ServerRef("s"), V1, slot);
        ProjectSpace space = new ProjectSpace("p", titled("orig"), V1);
        store.enableDurability(space, handle);
        store.writeSnapshot(slot, titled("orig"), V1);
        AttributeOperation mine = new AttributeOperation(BOOK, "subtitle", null, "mine");
        mine.apply(space.project());
        space.record(mine);
        token = space.currentCommitToken().value();
        capture(before);

        THEIRS.apply(space.project());
        space.rebaseTo(V2, space.pendingOperations(), List.of(THEIRS));
        capture(after);
        space.close();
        assertArrayEquals(before.get("state.snap"), after.get("state.snap"), "a journaled move leaves the checkpoint alone");
        assertTrue(after.get(SnapshotJournal.FILE).length > 0, "the move was journaled");
        assertFalse(Files.exists(dir.resolve("state.snap.staged")), "and not staged as a copy");
    }

    @AfterEach
    void clearProperty() {
        System.clearProperty("vellum.snapshotJournal.compactEntries");
    }

    private void capture(Map<String, byte[]> into) throws IOException {
        for (String file : FILES) {
            Path path = dir.resolve(file);
            into.put(file, Files.exists(path) ? Files.readAllBytes(path) : new byte[0]);
        }
    }

    private void put(String file, byte[] bytes) throws IOException {
        Files.write(dir.resolve(file), bytes);
    }

    private void stampStillLive() throws IOException {
        try (RandomAccessFile log = new RandomAccessFile(dir.resolve("pending.log").toFile(), "rw")) {
            assertEquals(-5, log.readInt(), "a rebase writes a checksummed stamp and retires it");
            log.seek(0);
            log.writeInt(-4);
        }
    }

    private void stampDamaged() throws IOException {
        try (RandomAccessFile log = new RandomAccessFile(dir.resolve("pending.log").toFile(), "rw")) {
            log.seek(3 * Integer.BYTES + 1);
            int b = log.read();
            log.seek(3 * Integer.BYTES + 1);
            log.write(b ^ 0x01);
        }
    }

    private ProjectSpace reopen() {
        return store.open(handle);
    }

    private static Object attr(ProjectSpace space, String feature) {
        return space.project().element(BOOK).getAttribute(feature);
    }

    private void assertBefore(ProjectSpace space) {
        assertEquals(V1, space.baseVersion());
        assertEquals("orig", attr(space, "title"));
        assertEquals("mine", attr(space, "subtitle"));
    }

    private void assertAfter(ProjectSpace space) {
        assertEquals(V2, space.baseVersion());
        assertEquals("theirs", attr(space, "title"), "v2's base, rebuilt from the checkpoint and the journal");
        assertEquals("mine", attr(space, "subtitle"));
    }

    @Test
    void aCompletedMoveReopensFromTheCheckpointAndTheJournal() {
        ProjectSpace space = reopen();
        assertAfter(space);
        space.close();
    }

    @Test
    void aCutAfterTheEntryAndBeforeTheRenameReopensAsBeforeAndDropsTheEntry() throws IOException {
        put("pending.log", before.get("pending.log"));
        put("header", before.get("header"));

        ProjectSpace space = reopen();
        assertBefore(space);
        space.close();
        assertEquals(0, Files.size(dir.resolve(SnapshotJournal.FILE)), "an entry whose commit point never came is cut");
    }

    @Test
    void aCutAfterTheRenameReopensAsAfterFromTheLiveStamp() throws IOException {
        put("header", before.get("header"));
        stampStillLive();

        ProjectSpace space = reopen();
        assertAfter(space);
        space.close();
    }

    @Test
    void aDamagedStampInTheWindowIsRepairedFromTheLastEntry() throws IOException {
        put("header", before.get("header"));
        stampStillLive();
        stampDamaged();

        ProjectSpace space = reopen();
        assertAfter(space);
        assertEquals(token, space.commitToken().value(), "the entry carries the stamp's token, and the repair restores it");
        space.close();
        ProjectSpace again = reopen();
        assertAfter(again);
        again.close();
    }

    @Test
    void aDamagedStampIsNotRepairedFromAnEntryWrittenForADifferentBatch() throws IOException {
        put("header", before.get("header"));
        stampStillLive();
        stampDamaged();
        SnapshotJournal.Entry entry = SnapshotJournal.read(dir).get(0);
        Files.delete(dir.resolve(SnapshotJournal.FILE));
        SnapshotJournal.append(dir, 0, entry.from(), entry.to(), entry.delta(), entry.token(), entry.digest() + 1);

        assertThrows(UnreadablePendingLogStampException.class, this::reopen);
    }

    @Test
    void aTornEntryWhoseMoveNeverHappenedReopensAsBefore() throws IOException {
        put("pending.log", before.get("pending.log"));
        put("header", before.get("header"));
        byte[] journal = after.get(SnapshotJournal.FILE);
        put(SnapshotJournal.FILE, java.util.Arrays.copyOf(journal, journal.length / 2));

        ProjectSpace space = reopen();
        assertBefore(space);
        space.close();
    }

    @Test
    void aJournalThatStopsShortOfTheLogIsRefused() throws IOException {
        put(SnapshotJournal.FILE, new byte[0]); // the log names v2; nothing rebuilds v2's base

        IllegalStateException refused = assertThrows(IllegalStateException.class, this::reopen);
        assertTrue(refused.getMessage().contains("v1") && refused.getMessage().contains("v2"), refused.getMessage());
    }

    @Test
    void movesChainAndTheCheckpointIsNotRewritten() throws IOException {
        ProjectSpace space = reopen(); // on a model this small one entry is past the byte bound, so this compacts
        byte[] checkpoint = Files.readAllBytes(dir.resolve("state.snap"));
        for (int i = 3; i <= 5; i++) {
            AttributeOperation next = new AttributeOperation(BOOK, "title", "theirs" + (i == 3 ? "" : i - 1),
                    "theirs" + i);
            next.apply(space.project());
            space.setBaseVersion(VersionId.of("v" + i), List.of(next));
        }
        space.close();
        assertArrayEquals(checkpoint, Files.readAllBytes(dir.resolve("state.snap")),
                "three moves, and the checkpoint the reopen wrote is still the one on disk");
        assertEquals(3, SnapshotJournal.read(dir).size());

        ProjectSpace reopened = reopen();
        assertEquals(VersionId.of("v5"), reopened.baseVersion());
        assertEquals("theirs5", attr(reopened, "title"));
        reopened.close();
    }

    @Test
    void anOpenPastTheThresholdFoldsTheJournalIntoANewCheckpoint() throws IOException {
        System.setProperty("vellum.snapshotJournal.compactEntries", "0");

        ProjectSpace space = reopen();
        assertAfter(space);
        space.close();
        assertEquals(0, SnapshotJournal.size(dir), "the journal was folded in");
        ProjectSpace again = reopen(); // from the new checkpoint alone
        assertAfter(again);
        again.close();
    }

    @Test
    void theSdksSnapshotWriteIsSkippedWhenTheJournalAlreadyReachesItsVersion() throws IOException {
        store.writeSnapshot(handle.stateKey(), titled("theirs"), V2);

        assertArrayEquals(before.get("state.snap"), Files.readAllBytes(dir.resolve("state.snap")),
                "v2's base is already on disk as v1's checkpoint and one entry; writing it whole again is the cost "
                        + "the journal exists to remove");
    }
}
