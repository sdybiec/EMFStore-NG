package com.humanfactor.emf.repository.clientkit.mapping;

import java.util.Optional;

/**
 * The per-family capability behind a {@link ContentType} (ADR 0014) — the metamodel-neutral generalization of the
 * EMF-specific {@link MetamodelDistribution.Access} + the EMF {@code MetamodelResolver}. A framework layer
 * {@link ContentTypes#bind binds} one handler per {@link #scheme() scheme} at start-up; the share and checkout flows
 * dispatch through {@link ContentTypes} without depending on any metamodeling framework.
 *
 * <p>This replaces "seam unbound &rarr; skip" with a modelled decision: a family with no downloadable schema simply
 * returns {@link Optional#empty()} from {@link #backingArtifact} (nothing to distribute), and a process that already
 * understands the schema returns {@code true} from {@link #isResolvable}. The EMF handler wraps today's
 * {@code WorkbenchMetamodelDistribution}/{@code MetamodelResolver} verbatim, so EMF checkout is unchanged.
 *
 * <p>Handlers are consulted on client threads and may be shared; implementations must be thread-safe.
 */
public interface ContentTypeHandler {

    /** The {@link ContentType#scheme()} this handler owns (e.g. {@value ContentType#SCHEME_EMF}, {@code "cambium"}). */
    String scheme();

    /**
     * Whether models of {@code contentType} can be interpreted in this process right now — so nothing needs
     * fetching. EMF: its metamodel is registered; a no-backing family (plain JSON kinds): always {@code true}.
     */
    boolean isResolvable(ContentType contentType);

    /**
     * The distributable schema bytes to publish at share so a peer that lacks the schema can fetch it (EMF: the
     * {@code .ecore} bundle), or {@link Optional#empty()} when the family has nothing downloadable to distribute.
     */
    Optional<byte[]> backingArtifact(ContentType contentType);

    /**
     * A stable, content-addressable key for the distribution catalog — <b>not</b> the raw {@link ContentType#format()}
     * (Cambium's version parameter would fragment the content-addressed catalog into one entry per version). EMF: the
     * nsURI; Cambium: {@code nsURI + "@" + version}. Only meaningful when {@link #backingArtifact} is non-empty.
     */
    String distributionKey(ContentType contentType);

    /**
     * Loads a fetched {@code artifact} into this process and persists it, so a subsequent {@link #isResolvable}
     * returns {@code true}. EMF: {@code fromEcore} + register + persist. A no-backing family may treat this as a no-op.
     */
    void register(ContentType contentType, byte[] artifact);
}
