package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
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

    private final Path dir;
    private final DurablePendingLog log;

    /** Opens (creating the directory and log file if absent) the durable log under {@code dir} with the fsync policy. */
    FilePendingLog(Path dir, boolean syncEachRecord) {
        try {
            Files.createDirectories(dir);
            this.dir = dir;
            this.log = new DurablePendingLog(dir.resolve(LOG), syncEachRecord);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot open pending log at " + dir, e);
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
