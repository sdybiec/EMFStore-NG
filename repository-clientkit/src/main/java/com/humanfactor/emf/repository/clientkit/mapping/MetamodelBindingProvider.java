package com.humanfactor.emf.repository.clientkit.mapping;

import java.util.List;
import java.util.Optional;

/**
 * The self-registration seam for a metamodel framework's {@link MetamodelBinding}s (ADR 0011) — discovered via
 * {@link java.util.ServiceLoader} (a {@code META-INF/services/…MetamodelBindingProvider} entry per binding module), so
 * a consumer that has {@code repository-clientkit-emf} or {@code repository-clientkit-jsonld} on its classpath gets the
 * binding automatically, and one that has neither falls back to the neutral substrate.
 *
 * <p>A binding is per-metamodel (EMF needs the {@code EPackage}, JSON-LD the {@code @context} id), so a provider builds
 * a binding on demand: from a distributed {@link MetamodelArtifact} (with bytes to parse — EMF) via {@link #bind
 * (MetamodelArtifact)}, or from a bare metamodel id (no bytes — JSON-LD) via {@link #bind(String)}. A provider returns
 * empty for anything it does not handle.
 */
public interface MetamodelBindingProvider {

    /** The framework family this provider binds (e.g. {@code "emf"}, {@code "jsonld"}) — for diagnostics. */
    String framework();

    /**
     * Build a binding from a distributed metamodel definition (its {@link MetamodelArtifact#format()} names the
     * encoding). Empty when this provider does not understand that format.
     */
    default Optional<MetamodelBinding<?>> bind(MetamodelArtifact metamodel) {
        return Optional.empty();
    }

    /**
     * Build a binding from a bare metamodel id, for a framework whose metamodel needs no separate blob (a JSON-LD
     * {@code @context}). Empty when this provider needs a definition it was not given.
     */
    default Optional<MetamodelBinding<?>> bind(String metamodelId) {
        return Optional.empty();
    }

    /**
     * The {@link MetamodelArtifact#format() formats} this provider can parse, e.g. {@code ["ecore"]}. Empty for a
     * provider that binds only from a bare id, and empty by default so a third-party provider need not change.
     *
     * <h2>Why a provider has to say this out loud</h2>
     * A metamodel is <b>published as bytes and fetched back as bytes</b>: the server stores a definition opaquely,
     * keyed by nsURI, and carries no format tag — deliberately, since it never interprets what it holds (ADR
     * 0004/0008). So a peer that downloads a definition has an id and a byte array, and {@link #bind(MetamodelArtifact)}
     * dispatches on a format nobody told it. That is the whole reason the inbound direction did not exist:
     * {@code BindingArtifactDistribution} publishes bindings and its {@code register} is a no-op, recorded as needing
     * "the structured {@code MetamodelArtifact} (id + format), which this share-time source does not carry".
     *
     * <p>Declaring the formats lets {@link MetamodelBindings#forDefinition} offer downloaded bytes to each provider
     * under each format that provider claims to read, and let the parse decide — the provider already returns empty
     * for a format it does not own and fails to parse bytes that are not what they claim, so reading <em>is</em> the
     * test. The alternative was a format tag on the wire, which would have changed the protocol and the server's
     * schema to recover something the client can determine for itself.
     */
    default List<String> formats() {
        return List.of();
    }
}
