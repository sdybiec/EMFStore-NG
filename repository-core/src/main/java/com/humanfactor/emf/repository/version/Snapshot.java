package com.humanfactor.emf.repository.version;

import com.humanfactor.emf.repository.model.Project;

import java.io.Serializable;

/**
 * A full project state attached to some versions for fast checkout (spec §4.3, §6.2).
 * The state is deep-copied in and out so a snapshot never aliases live project state.
 */
public final class Snapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    private final Project state;

    private Snapshot(Project state) {
        this.state = state;
    }

    /** Captures a snapshot from the given project (deep-copied). */
    public static Snapshot of(Project project) {
        return new Snapshot(project.copy());
    }

    /** A fresh, independent copy of the captured state. */
    public Project state() {
        return state.copy();
    }

    /**
     * The captured state <em>without</em> copying — valid only when the caller owns this snapshot exclusively, e.g. a
     * just-deserialized snapshot that is discarded immediately afterwards. Skips the deep copy {@link #state()} makes,
     * which for a large project (tens of thousands of elements) is a second full graph allocation. Prefer
     * {@link #state()} anywhere the snapshot may be shared or reused.
     */
    public Project stateOwned() {
        return state;
    }
}
