package com.humanfactor.emf.repository.clientkit.mapping;

import com.humanfactor.emf.repository.model.Project;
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

    /**
     * The content-type this process would rather read {@code stored} as — the family's own current version — when
     * {@code stored} trails it and the family can translate; {@link Optional#empty()} when there is nothing to do.
     *
     * <p><b>The version axis, stated neutrally</b> (ADR 0014 phase 6). A family whose schema identity carries a
     * version (Cambium: {@code v}) can be handed a model written at a version this process no longer speaks natively.
     * That is not a <em>fetch</em> problem — {@link #isResolvable} may well be {@code true}, because the process holds
     * a version it can translate <em>from</em> — so it cannot be expressed through the resolve/fetch/register trio
     * above. It is a <em>translation</em> problem, and this pair is where a family says so.
     *
     * <p>Empty is the right answer for every family with no version axis (EMF's nsURI is stable by construction; a
     * JSON-LD {@code @context} is identified, not versioned), which is why it is the default: a handler that does not
     * upgrade needs no code to say it does not.
     *
     * <p><b>Idempotent by contract:</b> {@code upgradeTarget(t)} must be empty for any {@code t} this method returns —
     * the target is where upgrading stops, so a caller can apply it once and be done rather than loop.
     */
    default Optional<ContentType> upgradeTarget(ContentType stored) {
        return Optional.empty();
    }

    /**
     * Translates {@code state} from {@code from} to {@code to}, returning the upgraded project — the act
     * {@link #upgradeTarget} proposes. Called only for a {@code (stored, target)} pair this handler itself proposed;
     * every other pair, and every family that proposes none, throws {@link UnsupportedOperationException}.
     *
     * <p><b>A function, not a mutation.</b> {@code state} must come back untouched — including its recorded
     * content-type stamps, which belong to the version it <em>was</em> written at. Re-stamping the result is the
     * flow's job ({@code WorkspaceActions.upgradeOnCheckout} via {@code ProjectMetamodel.restamp}), not the
     * handler's, because a handler that both translated and re-stamped would make the two indistinguishable and a
     * partial upgrade would leave a project claiming a version it is not at.
     *
     * <p>The neutral currency is deliberately a {@code Project} rather than bytes: it is what the repository stores
     * and what every family already maps to and from, so a family whose upgrader is byte-oriented (Cambium's
     * {@code ModelUpgrader}) owns that round trip itself — which is exactly the boundary
     * {@code CambiumMigrationStrategy} already draws.
     */
    default Project upgrade(Project state, ContentType from, ContentType to) {
        throw new UnsupportedOperationException(
                scheme() + " does not upgrade (" + from + " -> " + to + "); upgradeTarget() proposes none");
    }

    /**
     * The <b>editor</b> content-type ids a model of {@code contentType} should be offered to, most-specific first, or
     * an empty list when this family has no opinion (the default).
     *
     * <p>This is the one place the two "content types" in the tree are allowed to meet, in the one direction ADR 0014
     * permits: the <em>editor</em> axis (Eclipse {@code org.eclipse.core.runtime.content.IContentType} ids, routed by
     * {@code ModelEditorSelector}) may be <b>derived from</b> the schema axis (this {@link ContentType}) by the family
     * that owns the schema. The ids are opaque strings to the neutral kit — it neither builds nor validates them — and
     * nothing is inverted: a schema content-type is never derived from an editor one.
     *
     * <p><b>Why a family can answer where a probe cannot.</b> The RCP's existing route detects the editor content type
     * by <em>content</em>, feeding a synthetic XMI document carrying the metamodel namespace to the platform's
     * describers. That works precisely because the model is EMF: the probe is an XMI document and the describer is an
     * XMI namespace describer. A family whose models are not XMI has nothing to probe with, so its schema identity is
     * the only thing that can route it — and the handler is where that identity is already interpreted.
     *
     * <p>An id here is an <em>offer</em>, not a choice: {@code ModelEditorSelector} still requires the id to resolve
     * to a purpose-built registered editor, and falls through to the reflective editor when it does not. So a family
     * may name ids a given workbench has no editor for with no effect beyond the lookup.
     */
    default java.util.List<String> editorContentTypeIds(ContentType contentType) {
        return java.util.List.of();
    }
}
