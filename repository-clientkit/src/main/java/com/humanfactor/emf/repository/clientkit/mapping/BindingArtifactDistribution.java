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
 * at share); {@link #register} stays a no-op here.
 *
 * <h2>The register-in direction, and where it went</h2>
 * That no-op used to carry the reason "reconstructing a binding from raw downloaded bytes needs the structured
 * {@link MetamodelArtifact} (id + format), which this share-time source does not carry — a consumer that also needs
 * download-and-register binds a family-specific access for that." The observation was right and the conclusion was
 * a dead end: no consumer ever bound such an access, so for as long as that sentence stood, <b>the inbound
 * direction did not exist at all</b>. A metamodel could be published and no peer could turn it back into a binding,
 * which left four of the five collaborators a {@link MetamodelBinding} offers — mapper, live recorder, conflict
 * policy, validator — unreachable in any shipped client.
 *
 * <p>It is {@link MetamodelBindings#forDefinition} now, and neutral rather than family-specific: a provider declares
 * the {@link MetamodelBindingProvider#formats() formats it reads}, downloaded bytes are offered under each, and the
 * parse decides. This class stays publish-only because that is its job — {@code MetamodelDistribution.Access} is the
 * <em>bytes</em> seam, and the id it would need on register is not in the bytes.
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
