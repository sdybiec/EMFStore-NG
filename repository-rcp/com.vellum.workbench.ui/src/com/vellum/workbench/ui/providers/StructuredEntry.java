package com.vellum.workbench.ui.providers;

import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;

/**
 * A tree element below a project: a {@link DirNode} paired with its owning {@link ProjectSpaceView}. The SDK
 * {@code DirNode} carries a path but not a back-reference to its project, so the Model Explorer wraps it to
 * expand folders (which need {@code project.list(path)} — drill-down {@code vellum-rcp-scaffolding-and-shell.md} §7).
 */
public record StructuredEntry(ProjectSpaceView project, DirNode node) {
}
