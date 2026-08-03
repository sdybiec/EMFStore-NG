package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.model.ModelElementId;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.UUID;

/**
 * Resolves an {@link EObject} to its stable {@link ModelElementId} using the XMI id of
 * the resource it belongs to, assigning a fresh id on first sight (spec §4.1). Shared by
 * {@link EmfModelMapper} and {@link NotificationChangeRecorder} so identity is consistent.
 */
public final class EmfElementIds {

    private final XMIResource resource;

    public EmfElementIds(XMIResource resource) {
        this.resource = resource;
    }

    public ModelElementId of(EObject eo) {
        String id = resource.getID(eo);
        if (id == null) {
            id = UUID.randomUUID().toString();
            resource.setID(eo, id);
        }
        return ModelElementId.fromString(id);
    }
}
