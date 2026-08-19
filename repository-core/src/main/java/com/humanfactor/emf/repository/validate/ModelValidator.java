package com.humanfactor.emf.repository.validate;

import com.humanfactor.emf.repository.change.ChangePackage;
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

    /**
     * The conformance violations {@code change} <b>introduces</b> in {@code resulting} (the state {@code base + change}),
     * for a caller that has already proven {@code base} conformant — an <b>incremental</b> validation the server trust
     * boundary uses to avoid re-checking the whole model on every commit (ADR 0013). A validator that can localize its
     * checks may re-validate only the elements {@code change} could have affected (the changed elements and any element
     * whose validity depends on one); it MUST return the same violations a full {@link #validate(Project)} of
     * {@code resulting} would, <em>given a conformant {@code base}</em>. The default is that full validation — always
     * correct, never worse than the old behaviour — so a plain lambda validator needs no incremental logic and a caller
     * that cannot vouch for the base simply calls {@link #validate(Project)} instead.
     *
     * @param resulting the post-change state ({@code base} with {@code change} applied)
     * @param change    the change package whose introduced violations to find
     */
    default List<Violation> validate(Project resulting, ChangePackage change) {
        return validate(resulting);
    }
}
