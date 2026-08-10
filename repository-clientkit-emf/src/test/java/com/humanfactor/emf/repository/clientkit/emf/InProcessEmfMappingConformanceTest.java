package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.Project;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * The {@link EmfMappingContract} satisfied by a pure in-process round-trip: the mapped {@link Project} is
 * materialized back to EMF and re-mapped, exercising both directions of {@link EmfModelMapper} with no server. This is
 * the reference implementation of the contract; the over-the-wire run ({@code EmfMappingOverHttpConformanceTest} in
 * repository-integration-tests) must preserve exactly the same facets.
 */
class InProcessEmfMappingConformanceTest extends EmfMappingContract {

    @Override
    protected Project roundTrip(Project mapped) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet(metamodel());
        XMIResource remapped = mapper.toResource(mapped, metamodel(), rs, URI.createURI("shop-roundtrip.xmi"));
        return mapper.toProject(remapped);
    }
}
