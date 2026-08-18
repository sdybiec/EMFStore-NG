package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.clientkit.mapping.ChangeFidelity;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.ModelMapper;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;

import java.util.Optional;

/**
 * The JSON-LD reference {@link MetamodelBinding} (ADR 0008/0009/0011): bundles the collaborators a JSON-LD
 * {@code @context} contributes — the {@link JsonLdModelMapping} structural projection, snapshot-diff change capture
 * (there is no live edit stream; operations come from diffing {@code toProject} snapshots, e.g. via
 * {@link JsonLdSnapshotDiffer}), and the {@link FeatureConflictPolicy} derived from the document's {@code @list}-ness
 * (reference predicates are RDF sets unless listed). A JSON-LD context is a bare id that travels stamped on the
 * project, so it needs no separate distributed blob ({@link #metamodelArtifact()} is empty).
 */
public final class JsonLdMetamodelBinding implements MetamodelBinding<JsonLdDocument> {

    private final String contextId;
    private final JsonLdModelMapping mapper;

    public JsonLdMetamodelBinding(String contextId) {
        this.contextId = contextId;
        this.mapper = new JsonLdModelMapping(contextId);
    }

    @Override
    public String metamodelId() {
        return contextId;
    }

    @Override
    public ModelMapper<JsonLdDocument> mapper() {
        return mapper;
    }

    @Override
    public ChangeFidelity changeFidelity() {
        return ChangeFidelity.SNAPSHOT_DIFF; // RDF has no notification stream — diff toProject snapshots
    }

    @Override
    public Optional<ChangeRecorder> liveRecorder(JsonLdDocument model) {
        return Optional.empty(); // snapshot-diff fidelity: no live ChangeRecorder
    }

    @Override
    public Optional<FeatureConflictPolicy> conflictPolicy(JsonLdDocument model) {
        return Optional.of(mapper.conflictPolicy(model)); // ordering derived from the document's @list usage
    }

    @Override
    public Optional<MetamodelArtifact> metamodelArtifact() {
        return Optional.empty(); // the @context is an opaque id carried on the project, not a distributed blob
    }
}
