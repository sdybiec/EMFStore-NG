package com.vellum.workbench.emf;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * The {@link Resource.Factory} for the {@code vellum:} scheme (see {@link VellumModelUri}). Registered globally at
 * start-up ({@code MetamodelStartup}) in {@code Resource.Factory.Registry.INSTANCE}'s protocol map, so any resource
 * set — including one a generated EMF editor creates for itself — resolves a {@code vellum:} URI to a
 * {@link VellumLiveResource} that materializes the checked-out model and records edits back to its {@code ProjectSpace}.
 */
public final class VellumLiveResourceFactory implements Resource.Factory {

    @Override
    public Resource createResource(URI uri) {
        // A live space's own resource, lent to the asking editor's resource set (slice 4; LiveModels), when there is
        // one; otherwise a copy, as before. A refusal (the model is open in another editor) is thrown from here, and
        // ModelEditorOpener checks first so that the user sees it as a refused open rather than an error page.
        XMIResource live = LiveModels.lend(uri);
        return live != null ? live : new VellumLiveResource(uri);
    }
}
