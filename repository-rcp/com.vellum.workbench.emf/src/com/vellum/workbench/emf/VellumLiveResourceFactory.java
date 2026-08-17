package com.vellum.workbench.emf;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;

/**
 * The {@link Resource.Factory} for the {@code vellum:} scheme (see {@link VellumModelUri}). Registered globally at
 * start-up ({@code MetamodelStartup}) in {@code Resource.Factory.Registry.INSTANCE}'s protocol map, so any resource
 * set — including one a generated EMF editor creates for itself — resolves a {@code vellum:} URI to a
 * {@link VellumLiveResource} that materializes the checked-out model and records edits back to its {@code ProjectSpace}.
 */
public final class VellumLiveResourceFactory implements Resource.Factory {

    @Override
    public Resource createResource(URI uri) {
        return new VellumLiveResource(uri);
    }
}
