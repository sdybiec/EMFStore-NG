package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.ModelElementId;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Resolves an {@link EObject} to its stable {@link ModelElementId} using the XMI id of
 * the resource it belongs to, assigning a fresh id on first sight (spec §4.1). Shared by
 * {@link EmfModelMapper} and {@link NotificationChangeRecorder} so identity is consistent.
 *
 * <p>Ids are remembered per instance so identity survives a <em>detach</em>: an {@link XMIResource}
 * clears an object's xmi:id when it is removed from its container, but the
 * {@link NotificationChangeRecorder} sees a containment {@code REMOVE} notification only <em>after</em>
 * the detach — so without this memo it would mint a brand-new id for the very element it is recording a
 * <em>delete</em> of, and the delete would name an id the server never saw. Remembering the id (and
 * restoring it onto the object if the resource has since cleared it) keeps create/delete of the same
 * element on one identity through an undo/redo cycle.
 *
 * <p>The memo is <b>seeded from the resource's existing content at construction</b>, so this protection
 * also covers an element that is deleted <em>without ever having been edited first</em>: when the recorder
 * is installed on a materialized model, every element already carries its checked-out xmi:id, and capturing
 * those ids now means a later delete of a never-touched element still resolves to the id the server knows —
 * rather than minting a fresh one (which the server rejects as a "delete of unknown element").
 */
public final class EmfElementIds {

    private final XMIResource resource;
    private final Map<EObject, ModelElementId> remembered = new IdentityHashMap<>();

    /**
     * The one memo for {@code resource}: the one already attached to it, or a new one, attached.
     *
     * <p>A project and the recorder over it each built their own, and each construction walks the whole resource
     * asking it for every id: on a 628,146-element checkout the two walks were a fifth of the EMF build
     * (Sonoteca D-1025). One memo per resource also makes the shared identity the class note promises literal,
     * instead of two memos that agree because they were seeded from the same content.
     *
     * <p>Held by an adapter on the resource and not in a static map, because the memo references its resource and
     * a map keyed by the resource would keep both alive for ever; the adapter goes when the resource does.
     */
    public static EmfElementIds forResource(XMIResource resource) {
        Shared existing = (Shared) org.eclipse.emf.ecore.util.EcoreUtil.getExistingAdapter(
                resource, EmfElementIds.class);
        if (existing != null) {
            return existing.ids;
        }
        EmfElementIds ids = new EmfElementIds(resource);
        resource.eAdapters().add(new Shared(ids));
        return ids;
    }

    /** What carries a resource's memo; see {@link #forResource}. */
    private static final class Shared extends org.eclipse.emf.common.notify.impl.AdapterImpl {
        private final EmfElementIds ids;

        Shared(EmfElementIds ids) {
            this.ids = ids;
        }

        @Override
        public boolean isAdapterForType(Object type) {
            return type == EmfElementIds.class;
        }
    }

    public EmfElementIds(XMIResource resource) {
        this.resource = resource;
        for (Iterator<EObject> all = resource.getAllContents(); all.hasNext(); ) {
            EObject eo = all.next();
            String id = resource.getID(eo);
            if (id != null) {
                remembered.put(eo, ModelElementId.fromString(id)); // capture ids before any detach clears them
            }
        }
    }

    public ModelElementId of(EObject eo) {
        ModelElementId known = remembered.get(eo);
        if (known != null) {
            if (resource.getID(eo) == null) {
                resource.setID(eo, known.value()); // restore the id the resource cleared on detach
            }
            return known;
        }
        String id = resource.getID(eo);
        if (id == null) {
            id = UUID.randomUUID().toString();
            resource.setID(eo, id);
        }
        ModelElementId elementId = ModelElementId.fromString(id);
        remembered.put(eo, elementId);
        return elementId;
    }

    /**
     * The id {@code eo} is known by, put back on the resource if a detach cleared it, or {@code null} for an object
     * this memo has never seen. Unlike {@link #of} it mints nothing, so it can be asked of anything an EMF walk turns
     * up, such as a map entry, without giving that object an id it never had.
     */
    ModelElementId known(EObject eo) {
        ModelElementId known = remembered.get(eo);
        if (known != null && resource.getID(eo) == null) {
            resource.setID(eo, known.value());
        }
        return known;
    }
}
