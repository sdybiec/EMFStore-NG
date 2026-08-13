package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * A live model materialized off the UI thread by {@link ReflectiveModelEditor#materialize} and handed to the editor
 * through {@link ReflectiveModelEditorInput}. Opening a large model does its expensive work — reading the project's
 * snapshot ({@link ProjectSpace}) and building the EMF {@link XMIResource} — which the Open Model handler runs under a
 * progress dialog; the editor's {@code init} then adopts the result instead of repeating that work on the UI thread.
 *
 * @param projectId the checked-out project this was materialized from (guards against adopting a mismatched handoff)
 * @param space     the opened project space (also the recorder's target)
 * @param resource  the EMF resource built from the space's domain, ready for the editor to wire up
 */
record PreparedLiveModel(String projectId, ProjectSpace space, XMIResource resource) {
}
