package com.humanfactor.emf.repository.clientkit.mapping;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.client.validate.ModelValidator;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;

import java.util.Optional;

/**
 * A metamodel's opt-in "fast path" over the neutral core (ADR 0008/0011) — the bundle a per-metamodel binding
 * packages so a consumer can drive the full share/checkout/edit/merge flow without hand-wiring the pieces. It gathers
 * the four collaborators a framework contributes for one metamodel:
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
 *       one ({@link #metamodelArtifact()}).</li>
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
}
