package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.clientkit.mapping.ChangeFidelity;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.ModelMapper;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.ContainmentPolicy;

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

    /**
     * Empty, and this is a statement rather than an omission.
     *
     * <p>A {@link ContainmentPolicy} keys on a feature <b>name</b>. Generic JSON-LD records ownership <b>per
     * element</b> — the mapper writes {@code @vellum:owner}/{@code @vellum:ownerFeature} onto each embedded node —
     * so two elements under the same predicate can legitimately differ about whether their parent owns them. No
     * name-keyed declaration can express that, and the honest answers are empty or a guess.
     *
     * <p>Guessing would be the worse one in a specific way: the policy's consumers are a delete cascade and the
     * containment invariants, and a predicate wrongly called containment makes a delete take elements it does not
     * own. {@code JsonLdEditor} already reads the per-element back-pointers directly and needs no policy to do it,
     * so nothing is lost here that the family did not already have. A document that wants a name-keyed answer has
     * one: describe it with a Rubric, whose binding returns a real policy.
     */
    @Override
    public Optional<ContainmentPolicy> containmentPolicy(JsonLdDocument model) {
        return Optional.empty();
    }
}
