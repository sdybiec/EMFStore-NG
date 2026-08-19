package com.humanfactor.emf.repository.clientkit.mapping;

import java.util.Set;

/**
 * A {@link MetamodelDistribution.Access} that publishes a project's metamodel from its registered
 * {@link MetamodelBinding}'s {@link MetamodelBinding#metamodelArtifact() distributable artifact} — the structured
 * successor to the raw-bytes seam, and the client half of ADR 0013's <b>self-provisioned</b> server conformance.
 * Binding this (over a {@link MetamodelBindings} the consumer has populated) makes the existing share flow
 * ({@code WorkspaceActions.shareLocal} → {@code publishMetamodel}) <b>auto-upload the schema at share</b>: the server
 * then reconstructs the project's validator from those shipped bytes, with no per-project registration.
 *
 * <p>Generic over binding families — a Rubric binding ships {@code rubric-json}, an EMF binding {@code .ecore} — since
 * it reads only {@link MetamodelBinding#metamodelArtifact()}. It serves the <b>distribution-out</b> direction (publish
 * at share); the <b>register-in</b> direction ({@link #register}) is a no-op here, because reconstructing a binding
 * from raw downloaded bytes needs the structured {@link MetamodelArtifact} (id + format), which this share-time source
 * does not carry — a consumer that also needs download-and-register binds a family-specific access for that.
 */
public final class BindingArtifactDistribution implements MetamodelDistribution.Access {

    private final MetamodelBindings bindings;

    /** Publishes artifacts for the bindings registered in {@code bindings}. */
    public BindingArtifactDistribution(MetamodelBindings bindings) {
        this.bindings = bindings;
    }

    @Override
    public boolean isRegistered(String metamodelId) {
        return bindings.forId(metamodelId).isPresent();
    }

    @Override
    public byte[] metamodelFor(String metamodelId) {
        return bindings.forId(metamodelId)
                .flatMap(MetamodelBinding::metamodelArtifact)
                .map(MetamodelArtifact::bytes)
                .orElse(null);
    }

    @Override
    public Set<String> register(byte[] metamodel) {
        return Set.of(); // distribution-out only; see the class note on register-in
    }
}
