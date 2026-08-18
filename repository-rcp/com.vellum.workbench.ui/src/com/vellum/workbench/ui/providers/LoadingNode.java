package com.vellum.workbench.ui.providers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;

/**
 * A transient placeholder shown under a project while its project space is being materialized on a background
 * thread (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §7). Opening a large project reads and replays a
 * snapshot of tens of thousands of elements; doing that on the UI thread froze the Model Explorer for seconds when
 * the user expanded the project. The content provider instead returns this node immediately and refreshes the
 * project once the open completes, at which point the real children replace it.
 *
 * <p>Identity is by owning project so the viewer treats the placeholder as stable across refreshes.
 */
public record LoadingNode(ProjectSpaceView project) {
}
