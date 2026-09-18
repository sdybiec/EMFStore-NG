package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.clientkit.mapping.ChangeFidelity;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.ModelMapper;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.ContainmentPolicy;

import java.util.Optional;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * The EMF reference {@link MetamodelBinding} (ADR 0008/0011): bundles the four collaborators one EMF {@link EPackage}
 * contributes — the {@link EmfModelMapping} structural projection, live change capture via
 * {@link NotificationChangeRecorder}, the {@link FeatureConflictPolicy} derived from the metamodel's references
 * (ordered/unique/id + {@code @conflict} annotations), and the {@code .ecore} serialization for distribution
 * ({@link EmfMetamodels#toEcoreBundle}). Bound to one metamodel; {@link EmfMetamodelBindingProvider} builds it from a
 * distributed {@code .ecore} {@link MetamodelArtifact}.
 */
public final class EmfMetamodelBinding implements MetamodelBinding<XMIResource> {

    private final EPackage metamodel;
    private final EmfModelMapper engine;
    private final EmfModelMapping mapper;

    public EmfMetamodelBinding(EPackage metamodel) {
        this(metamodel, new EmfModelMapper());
    }

    public EmfMetamodelBinding(EPackage metamodel, EmfModelMapper engine) {
        this.metamodel = metamodel;
        this.engine = engine;
        this.mapper = new EmfModelMapping(metamodel, engine);
    }

    @Override
    public String metamodelId() {
        return metamodel.getNsURI();
    }

    @Override
    public ModelMapper<XMIResource> mapper() {
        return mapper;
    }

    @Override
    public ChangeFidelity changeFidelity() {
        return ChangeFidelity.LIVE_RECORDER; // EMF notifications drive a NotificationChangeRecorder
    }

    @Override
    public Optional<ChangeRecorder> liveRecorder(XMIResource model) {
        return Optional.of(new NotificationChangeRecorder(model));
    }

    @Override
    public Optional<FeatureConflictPolicy> conflictPolicy(XMIResource model) {
        return Optional.of(engine.conflictPolicy(metamodel)); // schema-derived; the model argument is not needed for EMF
    }

    /**
     * {@code EReference.isContainment()} across the metamodel, which is the authoritative answer to the question
     * the policy asks.
     *
     * <p>Always present: an Ecore metamodel always has an answer, even when it happens to declare no containment
     * at all. That is a policy saying "nothing is contained", which is a different statement from {@code empty()} —
     * see {@link MetamodelBinding#containmentPolicy} on why the distinction matters to a caller.
     */
    @Override
    public Optional<ContainmentPolicy> containmentPolicy() {
        return Optional.of(EcoreContainmentPolicy.of(metamodel));
    }

    /**
     * The single-valued reference feature names across the metamodel, from
     * {@code EmfModelMapper.singleValuedReferenceFeatures} — which already answers conservatively, excluding any
     * name with a many-valued homonym.
     *
     * <p>Unlike {@link #containmentPolicy()} this is a plain set with no present/absent distinction, because the
     * consumer has no use for one: an empty set and "no opinion" both mean the overlay grades nothing.
     */
    @Override
    public java.util.Set<String> singleValuedOpposites() {
        return new EmfModelMapper().singleValuedReferenceFeatures(metamodel);
    }

    @Override
    public Optional<MetamodelArtifact> metamodelArtifact() {
        return Optional.of(new MetamodelArtifact(metamodel.getNsURI(), MetamodelArtifact.ECORE,
                EmfMetamodels.toEcoreBundle(metamodel)));
    }
}
