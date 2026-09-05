package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.mapping.ModelMapper;
import com.humanfactor.emf.repository.model.Project;
import java.util.Objects;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * The EMF implementation of the framework-neutral {@link ModelMapper} seam (ADR 0008): binds one metamodel
 * ({@link EPackage}) and projects an EMF {@link XMIResource} to and from the repository's {@link Project} over the
 * existing {@link EmfModelMapper}. {@link #metamodelId()} is the metamodel's nsURI — the id Vellum persists with a
 * project so the checkout/open path can resolve this mapper without prompting.
 *
 * <p>{@link #toModel} materializes into a fresh {@link ResourceSet} each call (so successive materializations are
 * independent) with the bound metamodel and every package reachable from it registered — the same reachability the
 * reflective editor already relies on for cross-metamodel references.
 */
public final class EmfModelMapping implements ModelMapper<XMIResource> {

    /** A stable placeholder resource URI for a materialized model; each call gets its own resource set. */
    private static final URI MODEL_URI = URI.createURI("vellum:/model");

    private final EPackage metamodel;
    private final EmfModelMapper mapper;

    public EmfModelMapping(EPackage metamodel) {
        this(metamodel, new EmfModelMapper());
    }

    public EmfModelMapping(EPackage metamodel, EmfModelMapper mapper) {
        this.metamodel = Objects.requireNonNull(metamodel, "metamodel");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public String metamodelId() {
        return metamodel.getNsURI();
    }

    @Override
    public com.humanfactor.emf.repository.clientkit.mapping.ContentType contentType() {
        return com.humanfactor.emf.repository.clientkit.mapping.ContentType.of(
                com.humanfactor.emf.repository.clientkit.mapping.ContentType.SCHEME_EMF, metamodel.getNsURI());
    }

    @Override
    public Project toProject(XMIResource model) {
        return mapper.toProject(model);
    }

    @Override
    public XMIResource toModel(Project project) {
        ResourceSet resourceSet = mapper.newResourceSet(EmfTypes.reachable(metamodel).toArray(new EPackage[0]));
        return mapper.toResource(project, metamodel, resourceSet, MODEL_URI);
    }
}
