package com.humanfactor.emf.repository.client.validate;

import com.humanfactor.emf.repository.model.Project;

import java.util.List;

/**
 * Checks a neutral {@link Project} for instance-conformance against a metamodel and returns the {@link Violation}s it
 * finds (ADR 0013). It is <b>read-only</b> and framework-neutral: a metamodel binding contributes one (a Rubric-backed
 * validator, an EMF {@code Diagnostician}-backed one, …) via {@code MetamodelBinding.validator()}, and any seam that
 * holds the schema — the lift/ingress, the {@code SynchronizationController}'s pre-commit gate, or (opt-in) the server
 * trust boundary — runs it and then chooses a posture from the result. Detecting a violation and acting on it are
 * deliberately separated: this interface only detects.
 *
 * <p>An empty list means the model conforms as far as this validator checks. A validator may legitimately check only a
 * subset of a metamodel's constraints; the absence of a violation is "nothing this validator objects to", not a proof
 * of total conformance.
 *
 * <p>It lives in the client SDK (rather than the binding kit) so the {@code SynchronizationController} can run one as a
 * pre-commit gate; a binding above supplies the concrete validator.
 */
@FunctionalInterface
public interface ModelValidator {

    /** The conformance violations in {@code project}; empty when it conforms as far as this validator checks. */
    List<Violation> validate(Project project);
}
