package com.humanfactor.emf.repository.clientkit.emf;

import java.util.Iterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;

/**
 * Cheap, bounded size checks over a materialized EMF {@link Resource}. Used by the reflective editor to decide how
 * much of a model to auto-expand: a small model is expanded so its contents show at once, while a large one is left
 * collapsed so opening the editor does not render tens of thousands of tree rows up front.
 */
public final class ModelExtent {

    private ModelExtent() {
    }

    /**
     * Whether {@code resource} holds more than {@code limit} objects, counting at most {@code limit + 1} of them.
     * The walk stops the instant the limit is passed, so this stays cheap even for a huge model — it never iterates
     * the whole tree just to answer "is this big?".
     */
    public static boolean exceeds(Resource resource, int limit) {
        int count = 0;
        for (Iterator<EObject> it = resource.getAllContents(); it.hasNext(); ) {
            it.next();
            if (++count > limit) {
                return true;
            }
        }
        return false;
    }
}
