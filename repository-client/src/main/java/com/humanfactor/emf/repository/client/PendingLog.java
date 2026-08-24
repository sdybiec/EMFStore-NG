package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * SPI — the durable pending-op log behind {@link ProjectSpace} (spec §14.2/§14.3): the crash-recoverable record of a
 * project space's uncommitted operations plus its small header (identity, base version, in-flight commit token). The
 * two are co-persisted at one location and always written together, so they are one seam.
 *
 * <p>{@link FilePendingLog} is the default filesystem implementation (an append-only {@code pending.log} plus a text
 * {@code header} sidecar). A browser supplies an IndexedDB/OPFS implementation and hands it to
 * {@link ProjectSpace#enableDurability(PendingLog)} / {@link ProjectSpace#recover(PendingLog, com.humanfactor.emf.repository.model.Project)}.
 * Keeping this seam free of any filesystem type is what lets the offline-first engine transpile to the browser
 * (ADR 0015 phase 2) — the same reason the {@code WorkspaceStore} key became an opaque string in phase 2.1.
 *
 * <p>Durability contract: {@link #append} makes an operation durable across a process restart before it returns; an
 * fsync/flush policy (per-record vs group-commit) is the implementation's concern and is surfaced only through
 * {@link #flush}. {@link #readAll} must drop a torn trailing record (a partial write from a crash), never half-apply it.
 */
public interface PendingLog {

    /** Appends one operation, making it durable across a restart (fsync policy is the implementation's concern). */
    void append(AbstractOperation operation);

    /** Group-commit sync point: forces any not-yet-fsynced appends to stable storage (a no-op under per-record sync). */
    void flush();

    /** Reads back every intact operation in order; a torn trailing record is discarded, never half-applied. */
    List<AbstractOperation> readAll();

    /** Empties the log — after a confirmed commit, or when rewriting a canonized pending batch. */
    void clear();

    /** Persists the header: the space's {@code projectId}, its base version, and the in-flight commit token (may be null). */
    void writeHeader(String projectId, VersionId baseVersion, String commitToken);

    /** Reads the persisted header (identity, base version, commit token) for a recovering space. */
    PendingLogHeader readHeader();

    /** Releases the log's resources (e.g. closes the file handle). Best-effort; idempotent for callers. */
    void close();
}
