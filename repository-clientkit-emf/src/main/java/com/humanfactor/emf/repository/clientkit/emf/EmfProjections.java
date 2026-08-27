package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * The one place an EMF projection is materialized from a neutral replica.
 *
 * <p>Shared by {@link LazyEmfProjection} (option C) and {@link LiveEmfProjection} (option D) because the two
 * options differ in <em>when</em> they materialize, never in <em>how</em>. Two copies of this three-line
 * expression — a resource set seeded with the metamodel, a URI, {@code toProject}'s inverse — would be two
 * copies that could drift, and a projection that materializes differently from the one it is compared against is
 * exactly the silent divergence the whole option family is dangerous for.
 */
final class EmfProjections {

    private EmfProjections() {
    }

    static XMIResource materialize(Project replica, EPackage metamodel, EmfModelMapper mapper) {
        return mapper.toResource(replica, metamodel, mapper.newResourceSet(metamodel),
                URI.createURI("projection.xmi"));
    }
}
