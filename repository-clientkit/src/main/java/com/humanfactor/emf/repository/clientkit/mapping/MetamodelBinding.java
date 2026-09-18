package com.humanfactor.emf.repository.clientkit.mapping;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.ContainmentPolicy;

import java.util.Optional;
import java.util.Set;

/**
 * A metamodel's opt-in "fast path" over the neutral core (ADR 0008/0011) — the bundle a per-metamodel binding
 * packages so a consumer can drive the full share/checkout/edit/merge flow without hand-wiring the pieces. It gathers
 * the collaborators a framework contributes for one metamodel:
 *
 * <ol>
 *   <li><b>structural projection</b> — the {@link ModelMapper} that projects the framework model to and from a neutral
 *       {@code Project} ({@link #mapper()});</li>
 *   <li><b>change capture</b> — at {@link ChangeFidelity#LIVE_RECORDER live-recorder} fidelity a
 *       {@link ChangeRecorder} from {@link #liveRecorder}, else {@link ChangeFidelity#SNAPSHOT_DIFF snapshot-diff}
 *       ({@link #changeFidelity()});</li>
 *   <li><b>metamodel-derived conflict policy</b> — the {@link FeatureConflictPolicy} the merge path threads through the
 *       {@code SynchronizationController} so ordering/keying follow the schema ({@link #conflictPolicy});</li>
 *   <li><b>metamodel distribution</b> — the serialized metamodel definition to publish/fetch, when the framework has
 *       one ({@link #metamodelArtifact()});</li>
 *   <li><b>metamodel-derived containment</b> — which feature names hold children, for the consumers that must know
 *       what an edge <em>owns</em> ({@link #containmentPolicy}).</li>
 * </ol>
 *
 * <p>EMF ({@code repository-clientkit-emf}) and JSON-LD ({@code repository-clientkit-jsonld}) are the two reference
 * bindings; a binding self-registers a {@link MetamodelBindingProvider} so {@link MetamodelBindings} can resolve it
 * from a metamodel id. The neutral substrate stays the universal, binding-free fallback: when no binding resolves, a
 * consumer edits through the neutral {@code ApiChangeRecorder} and default conflict policy.
 *
 * @param <M> the framework's in-memory model representation (opaque to the neutral kit)
 */
public interface MetamodelBinding<M> {

    /** The canonical metamodel id this binding materializes — equal to {@code mapper().metamodelId()}. */
    String metamodelId();

    /** Structural projection: the framework ↔ neutral {@link ModelMapper}. */
    ModelMapper<M> mapper();

    /** Which change-capture fidelity this binding offers (spec §5.4). */
    ChangeFidelity changeFidelity();

    /**
     * A live {@link ChangeRecorder} for {@code model} when {@link #changeFidelity()} is
     * {@link ChangeFidelity#LIVE_RECORDER}; empty for a {@link ChangeFidelity#SNAPSHOT_DIFF} binding (whose edits are
     * captured by diffing {@code mapper().toProject(...)} snapshots instead).
     */
    Optional<ChangeRecorder> liveRecorder(M model);

    /**
     * The metamodel-derived {@link FeatureConflictPolicy} for {@code model} — feature ordering/keying drawn from the
     * schema (EMF: {@code EReference} ordered/unique/id + {@code @conflict} annotations; JSON-LD: {@code @list}-ness).
     * Empty leaves the neutral default in force.
     */
    Optional<FeatureConflictPolicy> conflictPolicy(M model);

    /**
     * The serialized metamodel definition to distribute (Option&nbsp;B), or empty when the metamodel needs no separate
     * blob (a JSON-LD {@code @context} travels as the bare id stamped on the project).
     */
    Optional<MetamodelArtifact> metamodelArtifact();

    /**
     * A {@link ModelValidator} that checks a neutral {@code Project} for instance-conformance against this binding's
     * schema (ADR 0013), or empty when the binding contributes no conformance checking. Read-only: a seam that holds
     * the schema (lift/ingress, a pre-commit gate, or an opt-in server trust boundary) runs it and chooses a posture
     * from the result. Empty by default so existing bindings need no change.
     */
    default Optional<ModelValidator> validator() {
        return Optional.empty();
    }

    /**
     * The metamodel-derived {@link ContainmentPolicy} — which feature <b>names</b> hold children — or empty when
     * the framework cannot answer by feature name. Empty by default so existing bindings need no change, exactly
     * as {@link #validator()} is.
     *
     * <p>It is a sibling of {@link #conflictPolicy} and takes <b>no model</b>, which is the one place the two
     * differ and is deliberate. Ordering is not always in the schema — the JSON-LD binding reads it from the
     * document's own {@code @list} usage — so that one needs an instance. Containment always is: EMF reads
     * {@code EReference.isContainment()}, Rubric reads its {@code "containment": true} declarations, and a family
     * with no schema to read answers empty rather than inferring from data. Threading a model through would have
     * meant a caller holding a {@code MetamodelBinding<?>} passing {@code null} down a path no implementation uses
     * and no test covered.
     *
     * <p>The consumers are the ones that must decide what an edge <em>owns</em>: a delete cascade
     * ({@code ApiChangeRecorder}), the containment invariants on a conflict surface
     * ({@code ConflictSurface.withContainment}), and server-side partitioning.
     *
     * <p><b>Why a framework may have to answer empty.</b> The policy keys on a feature name, and not every family
     * records ownership that way. Generic JSON-LD records it <em>per element</em> — two elements under the same
     * predicate can differ about who owns them — so no name-keyed declaration can express it, and that binding
     * returns empty rather than an approximation. A Rubric-described document is the opposite case: its grammar
     * declares {@code "containment": true} on a named feature, so the name is exactly the right key.
     *
     * <p>Empty means "no opinion", not "nothing is contained": a caller receiving empty leaves containment
     * unchecked rather than asserting the model is flat.
     */
    default Optional<ContainmentPolicy> containmentPolicy() {
        return Optional.empty();
    }

    /**
     * The reference feature <b>names</b> that are single-valued across the metamodel — the input a conflict
     * surface needs to raise the bidirectional opposite-endpoint conflict (spec §8.5). Empty by default, exactly
     * as {@link #containmentPolicy()} is.
     *
     * <p>{@code A.ref = B} implies {@code B.opposite = A}, and when that opposite is single-valued two actors
     * forcing it to different owners contradict — a conflict <b>neither operation names</b>. The set is what
     * tells a detector which endpoints are 1:1; with an empty set the overlay is inert, so a family with no
     * schema to read answers empty rather than guessing.
     *
     * <p><b>A plain name set rather than a policy object</b>, unlike {@link #containmentPolicy()}, because that
     * is what the consumer takes: operations are keyed by feature name and
     * {@code FineGrainedConflictStrategy} asks only "is this name 1:1". Wrapping it would add a type whose only
     * method is {@code contains}.
     *
     * <p><b>Conservative in the direction that matters.</b> A name belongs here only when <em>every</em> feature
     * with that name is single-valued — a many-valued homonym excludes it — because this overlay <em>raises</em>
     * severity, and a many-valued opposite mistaken for a 1:1 endpoint would invent a hard conflict.
     */
    default Set<String> singleValuedOpposites() {
        return Set.of();
    }
}
