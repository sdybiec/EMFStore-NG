package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR 0015 phase 2: {@link ProjectSpace} durability runs over the portable {@link PendingLog} seam with <b>no
 * filesystem</b> — the property that lets the offline-first engine transpile to the browser, where the log is backed by
 * IndexedDB/OPFS rather than {@link FilePendingLog}. This drives the seam with a pure in-memory implementation (the
 * shape a browser log takes) to prove enable → record → recover works entirely through the interface.
 */
class PendingLogSeamTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    /** An in-memory {@link PendingLog} — no {@code java.nio.file}, mirroring a browser IndexedDB-backed log. */
    private static final class InMemoryPendingLog implements PendingLog {
        private final List<AbstractOperation> ops = new ArrayList<>();
        private PendingLogHeader header;
        private boolean closed;

        @Override public void append(AbstractOperation operation) { ops.add(operation); }
        @Override public void flush() { /* nothing to fsync in memory */ }
        @Override public List<AbstractOperation> readAll() { return List.copyOf(ops); }
        @Override public void clear() { ops.clear(); }
        @Override public void writeHeader(String projectId, VersionId baseVersion, String commitToken) {
            this.header = new PendingLogHeader(projectId, baseVersion, commitToken);
        }
        @Override public PendingLogHeader readHeader() { return header; }
        @Override public void close() { closed = true; }
    }

    private static InMemoryProject baseWithTitle(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    private static String titleOf(ProjectSpace ps) {
        return (String) ps.project().element(BOOK).getAttribute("title");
    }

    @Test void enableRecordAndRecoverThroughAnInMemoryLog() {
        InMemoryPendingLog log = new InMemoryPendingLog();

        InMemoryProject base = baseWithTitle("A");
        ProjectSpace live = new ProjectSpace("proj", base, VersionId.of("v3"));
        live.enableDurability(log);                        // portable entry — no directory, no Path
        assertNotNull(log.readHeader(), "enabling durability wrote the header through the seam");

        AttributeOperation edit = new AttributeOperation(BOOK, "title", "A", "B");
        edit.apply(base);
        live.record(edit);                                 // recorded op appended to the in-memory log

        // "reopen" from the very same log, replaying onto a fresh base — the browser reload path
        ProjectSpace reopened = ProjectSpace.recover(log, baseWithTitle("A"));
        assertEquals("proj", reopened.projectId());
        assertEquals(VersionId.of("v3"), reopened.baseVersion());
        assertEquals("B", titleOf(reopened), "recovered state = base(A) + replayed pending(A→B)");
        assertEquals(1, reopened.pendingOperations().size());
    }

    @Test void headerCarriesBaseVersionAndCommitTokenAcrossRecovery() {
        InMemoryPendingLog log = new InMemoryPendingLog();
        ProjectSpace live = new ProjectSpace("proj", baseWithTitle("A"), VersionId.of("v3"));
        live.enableDurability(log);

        AttributeOperation edit = new AttributeOperation(BOOK, "title", "A", "B");
        edit.apply(live.project());
        live.record(edit);
        String token = live.currentCommitToken().value();  // mints + persists a token via the header

        ProjectSpace reopened = ProjectSpace.recover(log, baseWithTitle("A"));
        assertNotNull(reopened.commitToken(), "an in-flight token is recovered while pending is non-empty");
        assertEquals(token, reopened.commitToken().value());
    }

    @Test void clearedPendingNormalizesAwayALingeringToken() {
        InMemoryPendingLog log = new InMemoryPendingLog();
        ProjectSpace live = new ProjectSpace("proj", baseWithTitle("A"), VersionId.of("v3"));
        live.enableDurability(log);
        live.currentCommitToken();                          // token persisted in the header
        live.clearPending();                                // ops gone, but the header token lingers

        ProjectSpace reopened = ProjectSpace.recover(log, baseWithTitle("A"));
        assertNull(reopened.commitToken(), "empty pending + lingering token normalizes to no token");
        assertTrue(reopened.pendingOperations().isEmpty());
    }

    @Test void closeReleasesTheLogThroughTheSeam() {
        InMemoryPendingLog log = new InMemoryPendingLog();
        ProjectSpace live = new ProjectSpace("proj", baseWithTitle("A"), VersionId.of("v3"));
        live.enableDurability(log);
        live.close();
        assertTrue(log.closed, "close() releases the injected log");
        live.close(); // idempotent — a second close is a safe no-op
        assertFalse(live.hasPendingOperations());
    }
}
