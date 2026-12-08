package com.humanfactor.emf.repository.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.UnreadablePendingLogStampException;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Every place a power loss can land in a desktop rebase, and what the replica reopens as.
 *
 * <p>The protocol, in the order it reaches the disk: <b>stage</b> the new base snapshot beside the current one; rename
 * the new log in (its <b>stamp</b> names the new version); write the header <b>sidecar</b>; <b>retire</b> the stamp;
 * <b>promote</b> the staged snapshot. Each test below leaves the directory exactly as a cut after one of those steps
 * leaves it — built from the files a completed rebase wrote and the files it replaced — and reopens through the store.
 *
 * <p>The property is the one the browser's power-loss test asserts: the replica reopens as the state before the
 * rebase or the state after it, and never as one version's content under the other's label. Where the log's stamp
 * is damaged, the staged snapshot is the witness that repairs it — when it belongs to the log on disk, and only then.
 */
class TheBaseSnapshotMovesWithThePendingLogTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final VersionId V1 = VersionId.of("v1");
    private static final VersionId V2 = VersionId.of("v2");
    private static final String[] FILES = {"pending.log", "header", "state.snap"};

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

    /**
     * A replica at v1 with one local edit and a commit token in flight, rebased onto v2 by a merge that brought in an
     * incoming title — the files before and after captured, so each test can assemble its own cut.
     */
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

        new AttributeOperation(BOOK, "title", "orig", "theirs").apply(space.project()); // the merge brings v2 in
        space.rebaseTo(V2, space.pendingOperations());
        capture(after);
        assertFalse(Files.exists(dir.resolve("state.snap.staged")), "a completed rebase leaves no stage behind");
        space.close();
    }

    private void capture(Map<String, byte[]> into) throws IOException {
        for (String file : FILES) {
            into.put(file, Files.readAllBytes(dir.resolve(file)));
        }
    }

    private void put(String file, byte[] bytes) throws IOException {
        Files.write(dir.resolve(file), bytes);
    }

    /** The stage a rebase writes is the snapshot it later promotes, byte for byte. */
    private void stageLeftBehind() throws IOException {
        put("state.snap.staged", after.get("state.snap"));
        put("state.snap", before.get("state.snap"));
    }

    /** The stamp the rebase retired, made live again: the cut came before the retire. */
    private void stampStillLive() throws IOException {
        try (RandomAccessFile log = new RandomAccessFile(dir.resolve("pending.log").toFile(), "rw")) {
            assertEquals(-5, log.readInt(), "a rebase writes a checksummed stamp and retires it");
            log.seek(0);
            log.writeInt(-4);
        }
    }

    /** One flipped bit in the stamp's body: the version it names is no longer the one it was written with. */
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

    private static Object title(ProjectSpace space) {
        return space.project().element(BOOK).getAttribute("title");
    }

    private void assertBefore(ProjectSpace space) {
        assertEquals(V1, space.baseVersion());
        assertEquals("orig", title(space), "v1's content");
        assertEquals("mine", space.project().element(BOOK).getAttribute("subtitle"));
    }

    private void assertAfter(ProjectSpace space) {
        assertEquals(V2, space.baseVersion());
        assertEquals("theirs", title(space), "v2's content");
        assertEquals("mine", space.project().element(BOOK).getAttribute("subtitle"));
    }

    @Test
    void aCutAfterTheStageAndBeforeTheRenameReopensAsBefore() throws IOException {
        put("pending.log", before.get("pending.log"));
        put("header", before.get("header"));
        stageLeftBehind();

        ProjectSpace space = reopen();
        assertBefore(space);
        assertFalse(Files.exists(dir.resolve("state.snap.staged")), "a stage whose commit point never came is dropped");
        space.close();
    }

    @Test
    void aCutAfterTheRenameReopensAsAfterFromTheLiveStamp() throws IOException {
        put("header", before.get("header"));
        stageLeftBehind();
        stampStillLive();

        ProjectSpace space = reopen();
        assertAfter(space);
        assertFalse(Files.exists(dir.resolve("state.snap.staged")), "the stage is promoted, not left to be redone");
        space.close();
    }

    @Test
    void recoveringFromTheWindowFinishesTheRebaseSoALaterDamagedStampIsHarmless() throws IOException {
        put("header", before.get("header"));
        stageLeftBehind();
        stampStillLive();
        reopen().close(); // recovers through the live stamp, and finishes the rebase it interrupted

        stampDamaged(); // the stage is gone now, so a live stamp here could not be repaired
        ProjectSpace space = reopen();
        assertAfter(space);
        space.close();
    }

    @Test
    void aCutAfterTheSidecarReopensAsAfter() throws IOException {
        stageLeftBehind();
        stampStillLive();

        ProjectSpace space = reopen();
        assertAfter(space);
        space.close();
    }

    @Test
    void aCutAfterTheRetireAndBeforeThePromoteReopensAsAfter() throws IOException {
        stageLeftBehind();

        ProjectSpace space = reopen();
        assertAfter(space);
        space.close();
    }

    @Test
    void aDamagedStampInTheWindowIsRepairedFromTheStage() throws IOException {
        put("header", before.get("header"));
        stageLeftBehind();
        stampStillLive();
        stampDamaged();

        ProjectSpace space = reopen();
        assertAfter(space);
        assertEquals(token, space.commitToken().value(), "the stage carries the stamp's token, and the repair restores it");
        space.close();

        ProjectSpace again = reopen(); // the repair retired the damaged stamp and rewrote the header: it holds
        assertAfter(again);
        again.close();
    }

    @Test
    void aDamagedStampIsNotRepairedFromAStageWrittenForADifferentBatch() throws IOException {
        put("header", before.get("header"));
        stageLeftBehind();
        stampStillLive();
        stampDamaged();
        flipStagedDigest();

        assertThrows(UnreadablePendingLogStampException.class, this::reopen,
                "a stage for some other batch says nothing about this log's base");
    }

    @Test
    void aDamagedStampWithNoStageIsRefused() throws IOException {
        put("header", before.get("header"));
        put("state.snap", before.get("state.snap"));
        stampStillLive();
        stampDamaged();

        assertThrows(UnreadablePendingLogStampException.class, this::reopen);
    }

    @Test
    void aSnapshotOfOneVersionUnderALogOfAnotherIsRefused() throws IOException {
        put("state.snap", before.get("state.snap")); // v1's snapshot, v2's log, nothing staged: no protocol leaves this

        IllegalStateException refused = assertThrows(IllegalStateException.class, this::reopen);
        assertTrue(refused.getMessage().contains("v1") && refused.getMessage().contains("v2"), refused.getMessage());
    }

    @Test
    void aSnapshotFromBeforeVersionsIsStillOpened() throws IOException {
        store.writeSnapshot(handle.stateKey(), titled("theirs")); // the unlabelled form, as written before 1.0.0

        ProjectSpace space = reopen();
        assertAfter(space);
        space.close();
    }

    @Test
    void aFastForwardIsStagedLikeARebase() throws IOException {
        ProjectSpace space = reopen();
        space.revert(); // nothing pending, so the update is a fast-forward
        new AttributeOperation(BOOK, "title", "theirs", "v3").apply(space.project());
        space.setBaseVersion(VersionId.of("v3"));
        space.close();

        ProjectSpace reopened = reopen();
        assertEquals(VersionId.of("v3"), reopened.baseVersion());
        assertEquals("v3", title(reopened));
        assertNull(reopened.project().element(BOOK).getAttribute("subtitle"));
        reopened.close();
    }

    /** Changes the batch digest a stage recorded, as if the stage had been written for some other log. */
    private void flipStagedDigest() throws IOException {
        Path staged = dir.resolve("state.snap.staged");
        byte[] bytes = Files.readAllBytes(staged);
        ByteBuffer head = ByteBuffer.wrap(bytes);
        head.getInt();                               // magic
        head.position(head.position() + 2 + Short.toUnsignedInt(head.getShort(head.position()))); // version
        head.get();                                  // has-token flag
        head.position(head.position() + 2 + Short.toUnsignedInt(head.getShort(head.position()))); // token
        bytes[head.position()] ^= 0x01;              // the digest's first byte
        Files.write(staged, bytes);
    }
}
