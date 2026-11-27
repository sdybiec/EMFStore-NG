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
        VellumModelUri id = VellumModelUri.parse(uri);
        if (id.isHistorical()) {
            // A past version: the snapshot OpenVersionHandler fetched off the display thread, offered for this URI just
            // before the editor opened. Never fetched here, where the load runs on the display thread
            // (HistoricalModels), and never the live model or a recording copy, whatever the URI's other parts say.
            XMIResource snapshot = HistoricalModels.take(uri);
            if (snapshot == null) {
                throw new IllegalStateException("A past version must be fetched before its editor opens: "
                        + id.projectId() + " @ " + id.version().value() + ". Open it with Open Version, which fetches"
                        + " it off the display thread and hands it to the editor.");
            }
            snapshot.setURI(uri);
            return snapshot;
        }
        // A live space's own resource, lent to the asking editor's resource set (slice 4; LiveModels), when there is
        // one; otherwise a copy, as before. A refusal (the model is open in another editor) is thrown from here, and
        // ModelEditorOpener checks first so that the user sees it as a refused open rather than an error page.
        XMIResource live = LiveModels.lend(uri);
        return live != null ? live : new VellumLiveResource(uri);
    }
}
