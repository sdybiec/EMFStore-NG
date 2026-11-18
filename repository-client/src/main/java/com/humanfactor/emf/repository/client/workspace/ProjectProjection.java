package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.Project;

/**
 * <b>What a project space opens over</b>: the hook that lets a host hold an opened space's state in a form of its own,
 * such as a live EMF model, instead of the neutral project its snapshot decodes to.
 *
 * <h2>Why at open, and only there</h2>
 * A {@link ProjectSpace}'s project is final: whatever a space opens with, it keeps. A host that wants a project an
 * editor can show directly (the shared-model work's slice 2) therefore cannot convert a space once an editor asks; it
 * has to choose when the space is built. Every live space in a workspace is built in one place, the store's
 * {@code open}: a checkout, a share and a new local project each write a snapshot and close their space, and the
 * node reopens it lazily through the store. So that is where this applies, to the snapshot's base, before the pending
 * log is replayed onto it, so the replay runs on the form the space will keep.
 *
 * <h2>Two calls, because building and publishing are different moments</h2>
 * {@link #project} runs while the space is being built, on whatever thread opens it, and a host that confines its
 * project to one thread cannot do so yet: the replay that follows runs on that same thread. {@link #opened} runs once
 * the space is complete and about to be published, which is when such a host starts enforcing.
 */
public interface ProjectProjection {

    /** The neutral projection: a space opens over the snapshot's own project, as it always has. */
    ProjectProjection NEUTRAL = base -> base;

    /**
     * The project the space should hold, built from {@code base}, the decoded snapshot. May return {@code base}
     * itself. Must hold exactly {@code base}'s state: the pending log is replayed onto whatever this returns.
     */
    Project project(Project base);

    /** Called once {@code space} is fully opened and replayed, before anything else can see it. Default: nothing. */
    default void opened(ProjectSpace space) {
    }
}
