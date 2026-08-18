package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.clientkit.mapping.ChangeFidelity;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.ModelMapper;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;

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

    @Override
    public Optional<MetamodelArtifact> metamodelArtifact() {
        return Optional.of(new MetamodelArtifact(metamodel.getNsURI(), MetamodelArtifact.ECORE,
                EmfMetamodels.toEcoreBundle(metamodel)));
    }
}
