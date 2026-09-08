package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Default filesystem {@link PendingLog}: an append-only, crash-consistent {@link DurablePendingLog}
 * ({@code pending.log}) plus a text {@link Header} sidecar ({@code header}), both under one directory (spec §14.2).
 * This is the sole place the pending-log seam touches {@code java.nio.file} — a browser store implements
 * {@link PendingLog} over IndexedDB/OPFS instead (ADR 0015 phase 2).
 */
@com.humanfactor.emf.repository.GwtIncompatible // filesystem impl — stripped from the browser transpile
final class FilePendingLog implements PendingLog {

    private static final String LOG = "pending.log";
    private static final String HEADER = "header";

    private static final String REWRITE = "pending.log.rewriting";

    private final Path dir;
    private final boolean syncEachRecord;
    private DurablePendingLog log; // replaced by rewrite(), which swaps the file underneath it

    /** Opens (creating the directory and log file if absent) the durable log under {@code dir} with the fsync policy. */
    FilePendingLog(Path dir, boolean syncEachRecord) {
        try {
            Files.createDirectories(dir);
            this.dir = dir;
            this.syncEachRecord = syncEachRecord;
            this.log = new DurablePendingLog(dir.resolve(LOG), syncEachRecord);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot open pending log at " + dir, e);
        }
    }

    /**
     * Replaces the log by writing a complete replacement beside it and renaming it into place.
     *
     * <h2>Why the rename, and what it does and does not buy</h2>
     * The batch is written to {@code pending.log.rewriting} and fsynced <em>before</em> anything replaces the live
     * log, so at every instant the directory holds one intact log: the old one until the rename, the new one
     * after. {@code ATOMIC_MOVE} is what makes the changeover indivisible, and it is the reason the temp file is a
     * sibling — an atomic move is only guaranteed within a filesystem.
     *
     * <p>What it does not buy is a durable <em>directory entry</em>: POSIX wants the containing directory fsynced
     * after a rename, and the JDK exposes no portable way to do that. So a power loss in the instant after the
     * rename can still, on some filesystems, come back to the old log. That is the honest residual, and it is a
     * different failure from the one this replaces: coming back to the previous batch loses at most the reshape
     * (a canonization, an undo, a trim), where truncate-then-rebuild lost the entire batch. Recovery from the
     * previous contents is always sound — the operations are all still there — which is why this ordering is the
     * safe one.
     *
     * <p>A leftover {@code pending.log.rewriting} means power was lost before the rename. It is deleted rather
     * than consulted: it is by definition the copy that never became authoritative, and recovery reads only
     * {@code pending.log}, which in that case is still the previous intact batch.
     */
    @Override public void rewrite(List<AbstractOperation> operations) {
        Path replacement = dir.resolve(REWRITE);
        try {
            Files.deleteIfExists(replacement); // a leftover from an earlier interrupted rewrite; never authoritative
            DurablePendingLog staged = new DurablePendingLog(replacement, false);
            try {
                for (AbstractOperation operation : operations) {
                    staged.append(operation);
                }
                staged.flushAlways(); // fsync the whole replacement BEFORE it can replace anything
            } finally {
                staged.close();
            }
            log.close(); // release the handle on the outgoing file so the rename can take effect for readers
            Files.move(replacement, dir.resolve(LOG), StandardCopyOption.ATOMIC_MOVE);
            log = new DurablePendingLog(dir.resolve(LOG), syncEachRecord);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot rewrite pending log at " + dir, e);
        }
    }

    @Override public void append(AbstractOperation operation) {
        log.append(operation);
    }

    @Override public void flush() {
        log.flush();
    }

    @Override public List<AbstractOperation> readAll() {
        return log.readAll();
    }

    @Override public void clear() {
        log.clear();
    }

    @Override public void writeHeader(String projectId, VersionId baseVersion, String commitToken) {
        try {
            Header.write(dir.resolve(HEADER), projectId, baseVersion, commitToken);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write header at " + dir, e);
        }
    }

    @Override public PendingLogHeader readHeader() {
        try {
            Header header = Header.read(dir.resolve(HEADER));
            return new PendingLogHeader(header.projectId, header.baseVersion, header.commitToken);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read header at " + dir, e);
        }
    }

    @Override public void close() {
        try {
            log.close();
        } catch (IOException ignored) {
            // best-effort: nothing a caller can do, and the descriptor is reclaimed at process exit
        }
    }
}
