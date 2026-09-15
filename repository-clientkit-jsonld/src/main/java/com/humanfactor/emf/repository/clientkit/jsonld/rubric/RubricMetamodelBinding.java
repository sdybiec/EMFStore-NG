package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.clientkit.mapping.ChangeFidelity;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.ModelMapper;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.ContainmentPolicy;

import java.util.Optional;

/**
 * A {@link MetamodelBinding} backed by a {@link Rubric} — Vellum's EMF-free JSON metamodel as a full binding
 * ({@code docs/design/rubric-metamodel-grammar.md}, {@code docs/design/emfjson-binding-seam.md}). Its structural
 * projection is the shared {@link JsonLdModelMapping} (a Rubric describes an id-mode JSON / emfjson instance graph, which
 * lifts to a {@link JsonLdDocument}); change capture is snapshot-diff, like the JSON-LD binding.
 *
 * <p>What a Rubric adds over the plain JSON-LD binding is <b>schema-derived</b> answers: the {@link #conflictPolicy}
 * comes from the Rubric's declared per-feature ordering/keying ({@link RubricConflictPolicy}) rather than a heuristic
 * read of the document's {@code @list} usage, and the metamodel <b>is</b> a distributable artifact — its
 * {@code rubric-json} bytes — so a peer fetches and reconstructs the binding on checkout ({@link #metamodelArtifact()}).
 */
public final class RubricMetamodelBinding implements MetamodelBinding<JsonLdDocument> {

    private final Rubric rubric;
    private final byte[] source;
    private final JsonLdModelMapping mapper;
    private final FeatureConflictPolicy conflictPolicy;
    private final RubricValidator validator;
    private final ContainmentPolicy containmentPolicy;

    /** Builds a binding over {@code rubric}; {@code source} is the {@code rubric-json} bytes it was parsed from, redistributed as-is. */
    public RubricMetamodelBinding(Rubric rubric, byte[] source) {
        this.rubric = rubric;
        this.source = source.clone();
        this.mapper = new JsonLdModelMapping(rubric.id());
        this.conflictPolicy = RubricConflictPolicy.of(rubric);
        this.validator = RubricValidator.of(rubric); // lenient, self-contained; imports resolve to none here (ADR 0013)
        this.containmentPolicy = RubricContainmentPolicy.of(rubric);
    }

    /** The Rubric this binding materializes. */
    public Rubric rubric() {
        return rubric;
    }

    @Override
    public String metamodelId() {
        return rubric.id();
    }

    @Override
    public ModelMapper<JsonLdDocument> mapper() {
        return mapper;
    }

    @Override
    public ChangeFidelity changeFidelity() {
        return ChangeFidelity.SNAPSHOT_DIFF; // an id-mode JSON graph has no notification stream — diff toProject snapshots
    }

    @Override
    public Optional<ChangeRecorder> liveRecorder(JsonLdDocument model) {
        return Optional.empty();
    }

    @Override
    public Optional<FeatureConflictPolicy> conflictPolicy(JsonLdDocument model) {
        return Optional.of(conflictPolicy); // derived from the Rubric's declarations, not the document's @list-ness
    }

    @Override
    public Optional<MetamodelArtifact> metamodelArtifact() {
        return Optional.of(new MetamodelArtifact(rubric.id(), MetamodelArtifact.RUBRIC_JSON, source.clone()));
    }

    @Override
    public Optional<ModelValidator> validator() {
        return Optional.of(validator); // instance-conformance against the Rubric (ADR 0013, step 1)
    }

    /**
     * Derived from the Rubric's own {@code "containment": true} declarations, on references and on feature-map
     * members alike — see {@link RubricContainmentPolicy}.
     *
     * <p>This is the answer the plain JSON-LD binding cannot give. Both produce the same neutral projection; only
     * this one has a schema naming which features own what they point at, which is the whole difference a Rubric
     * makes. Always present, and schema-derived, so the model argument is unused.
     */
    @Override
    public Optional<ContainmentPolicy> containmentPolicy(JsonLdDocument model) {
        return Optional.of(containmentPolicy);
    }
}
