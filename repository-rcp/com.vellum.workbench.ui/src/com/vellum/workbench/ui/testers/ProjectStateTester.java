package com.vellum.workbench.ui.testers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.vellum.workbench.ui.providers.StructuredEntry;
import org.eclipse.core.expressions.PropertyTester;

/**
 * Core-expression property tester for a workspace project's server binding, used to gate the server-sync actions
 * (Commit / Update / Sync) so they are enabled only for a project that actually exists on a server. The single
 * property {@code onServer} is true when the selected element resolves to a {@link ProjectSpaceView} whose
 * {@link com.humanfactor.emf.repository.clientkit.ProjectState state} is <em>on the server</em> (SHARED or
 * CHECKED_OUT), and false for a {@code LOCAL}, never-shared project.
 *
 * <p><b>Why it exists.</b> Commit/Update/Sync were gated on {@code workspaceProjectSelected}, which matches any
 * project row — including a purely local one. Committing a local project sent the change set to the connected server,
 * where the project does not exist, and the user saw a raw {@code access denied: … may not WRITE} error. A local
 * project must be Shared first; until then the server actions are simply not applicable, so they are disabled.
 *
 * <p>The receiver is either a {@link ProjectSpaceView} (the project row) or a {@link StructuredEntry} (a model/folder/file
 * inside it); both resolve to the owning {@code ProjectSpaceView}. The state is read straight off the node — no network —
 * so enablement evaluation stays instant, and it re-reads live, so a project flips from disabled to enabled the moment
 * a Share promotes it. Registered on {@code java.lang.Object} (like {@code RemoteProjectRoleTester}) so the
 * {@code <test>} never throws a {@code CoreException} on an unrelated selection — any non-project receiver is false.
 */
public final class ProjectStateTester extends PropertyTester {

    @Override
    public boolean test(Object receiver, String property, Object[] args, Object expectedValue) {
        if (!"onServer".equals(property)) {
            return false;
        }
        ProjectSpaceView project = projectOf(receiver);
        return project != null && project.state().isOnServer();
    }

    /** The owning project of the selection: the node itself, or the project a structure row belongs to; else null. */
    private static ProjectSpaceView projectOf(Object receiver) {
        if (receiver instanceof ProjectSpaceView node) {
            return node;
        }
        if (receiver instanceof StructuredEntry entry) {
            return entry.project();
        }
        return null;
    }
}
