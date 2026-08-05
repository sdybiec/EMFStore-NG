package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Client-side handle for one shared/checked-out project (spec §3.1): the local model
 * state, the base version, and the list of pending (uncommitted) operations.
 *
 * <p>Composite grouping is supported via {@link #beginComposite()} /
 * {@link #endComposite()}: operations recorded between the two are wrapped into one
 * {@link CompositeOperation}; nesting is allowed.
 *
 * <p>When durability is enabled (spec §14.2) the pending list is mirrored to a
 * crash-recoverable {@link DurablePendingLog}, so offline work survives a restart.
 */
public final class ProjectSpace {

    private final String projectId;
    private final Project project;
    private VersionId baseVersion; // null until shared/checked out

    private final List<AbstractOperation> pending = new ArrayList<>();
    private final Deque<List<AbstractOperation>> compositeStack = new ArrayDeque<>();

    private Path durabilityDir;
    private DurablePendingLog log; // null unless durability enabled

    public ProjectSpace(String projectId, Project project) {
        this(projectId, project, null);
    }

    public ProjectSpace(String projectId, Project project, VersionId baseVersion) {
        this.projectId = projectId;
        this.project = project;
        this.baseVersion = baseVersion;
    }

    public String projectId() {
        return projectId;
    }

    public Project project() {
        return project;
    }

    public VersionId baseVersion() {
        return baseVersion;
    }

    public void setBaseVersion(VersionId baseVersion) {
        this.baseVersion = baseVersion;
        if (log != null) {
            writeHeader();
        }
    }

    // ---- recording -------------------------------------------------------------

    /** Records one operation, respecting any open composite boundary. */
    public void record(AbstractOperation operation) {
        List<AbstractOperation> open = compositeStack.peek();
        if (open != null) {
            open.add(operation);
        } else {
            pending.add(operation);
            if (log != null) {
                log.append(operation);
            }
        }
    }

    public void beginComposite() {
        compositeStack.push(new ArrayList<>());
    }

    /** Closes the innermost composite; a no-op if nothing was recorded within it. */
    public void endComposite() {
        List<AbstractOperation> ops = compositeStack.pop();
        if (!ops.isEmpty()) {
            record(new CompositeOperation(ops));
        }
    }

    // ---- pending list ----------------------------------------------------------

    public List<AbstractOperation> pendingOperations() {
        return List.copyOf(pending);
    }

    public boolean hasPendingOperations() {
        return !pending.isEmpty();
    }

    /**
     * Canonizes the pending operations in place (spec §5.3): normalizes each operation and reduces the
     * sequence, so inverse-adjacent pairs (e.g. an edit then its undo) annihilate and sequential attribute
     * sets merge. May leave the pending list empty. Rewrites the durable log to match when durability is on.
     */
    public void canonizePending() {
        List<AbstractOperation> canonized = Canonization.canonize(pending);
        pending.clear();
        pending.addAll(canonized);
        if (log != null) {
            rewriteLog();
        }
    }

    /** Clears the pending list — called after a confirmed commit (spec §7.1). */
    public void clearPending() {
        pending.clear();
        if (log != null) {
            log.clear();
        }
    }

    // ---- durability (spec §14.2) ----------------------------------------------

    /** How the durable pending log fsyncs (spec §14.2). */
    public enum DurabilityMode {
        /** fsync after every recorded operation — survives a power loss, but fsync-bound. */
        SYNC_EACH,
        /**
         * Write each operation (durable across a process restart) but batch the fsync into
         * {@link #flush()} — one fsync amortized over many records. Far higher offline-edit
         * throughput; a power loss can drop records written since the last {@code flush}.
         */
        GROUP_COMMIT
    }

    /** Enables crash-recoverable persistence under {@code dir} with a per-record fsync (spec §14.2). */
    public void enableDurability(Path dir) {
        enableDurability(dir, DurabilityMode.SYNC_EACH);
    }

    /**
     * Enables crash-recoverable persistence of the pending list under {@code dir} with the given
     * fsync policy. Under {@link DurabilityMode#GROUP_COMMIT} call {@link #flush()} at save points
     * (idle, app close, before a sync) to bound what a power loss could drop.
     */
    public void enableDurability(Path dir, DurabilityMode mode) {
        try {
            java.nio.file.Files.createDirectories(dir);
            this.durabilityDir = dir;
            this.log = new DurablePendingLog(dir.resolve("pending.log"), mode == DurabilityMode.SYNC_EACH);
            writeHeader();
            rewriteLog(); // persist anything already pending
        } catch (IOException e) {
            throw new UncheckedIOException("cannot enable durability at " + dir, e);
        }
    }

    /** Forces any group-committed pending records to disk (a power-loss sync point; else a no-op). */
    public void flush() {
        if (log != null) {
            log.flush();
        }
    }

    /**
     * Recovers a project space from a durability directory (spec §14.2): reads the
     * base version and pending log, replays the pending operations onto {@code baseState}
     * to reconstruct the pre-crash local state, and re-attaches the log.
     */
    public static ProjectSpace recover(Path dir, Project baseState) {
        try {
            Header header = Header.read(dir.resolve("header"));
            ProjectSpace ps = new ProjectSpace(header.projectId, baseState, header.baseVersion);
            DurablePendingLog log = new DurablePendingLog(dir.resolve("pending.log"));
            List<AbstractOperation> recovered = log.readAll();
            for (AbstractOperation op : recovered) {
                ps.pending.add(op);
                op.apply(baseState); // rebuild local state = base + pending
            }
            ps.durabilityDir = dir;
            ps.log = log;
            return ps;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot recover project space from " + dir, e);
        }
    }

    private void writeHeader() {
        try {
            Header.write(durabilityDir.resolve("header"), projectId, baseVersion);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write header", e);
        }
    }

    private void rewriteLog() {
        log.clear();
        for (AbstractOperation op : pending) {
            log.append(op);
        }
        log.flush(); // make the rewritten batch durable (a no-op under sync-each)
    }
}
