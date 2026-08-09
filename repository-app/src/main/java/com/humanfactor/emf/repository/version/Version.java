package com.humanfactor.emf.repository.version;

import com.humanfactor.emf.repository.change.ChangePackage;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * An immutable stored state of a project — a node in the version tree (spec §4.3).
 *
 * <p>Holds the {@link ChangePackage} that transformed its predecessor into it, and may
 * hold a full-state {@link Snapshot}. Tree links ({@code previous}, {@code next},
 * {@code mergedFrom}) are stored as {@link VersionId}s and resolved through the
 * persistence provider.
 */
public final class Version implements Serializable {

    private static final long serialVersionUID = 1L;

    private final VersionId id;
    private final String branch;
    private final int sequence;
    private final VersionId previous;      // null for the root version
    private final VersionId mergedFrom;    // null unless this version is a cross-branch merge
    private final ChangePackage changePackage;
    private final Snapshot snapshot;       // null unless a snapshot is materialized here
    private final List<VersionId> next = new ArrayList<>();

    public Version(VersionId id, String branch, int sequence, VersionId previous,
                   VersionId mergedFrom, ChangePackage changePackage, Snapshot snapshot) {
        this.id = id;
        this.branch = branch;
        this.sequence = sequence;
        this.previous = previous;
        this.mergedFrom = mergedFrom;
        this.changePackage = changePackage;
        this.snapshot = snapshot;
    }

    public VersionId id() {
        return id;
    }

    public String branch() {
        return branch;
    }

    public int sequence() {
        return sequence;
    }

    public VersionId previous() {
        return previous;
    }

    public VersionId mergedFrom() {
        return mergedFrom;
    }

    public ChangePackage changePackage() {
        return changePackage;
    }

    public Snapshot snapshot() {
        return snapshot;
    }

    public boolean hasSnapshot() {
        return snapshot != null;
    }

    public List<VersionId> next() {
        return next;
    }

    /** Registers a child version id (maintained by the versioning engine on append). */
    public void addNext(VersionId child) {
        next.add(child);
    }

    @Override
    public String toString() {
        return "Version(" + id + ", branch=" + branch + ", seq=" + sequence
                + (snapshot != null ? ", snapshot" : "") + ")";
    }
}
