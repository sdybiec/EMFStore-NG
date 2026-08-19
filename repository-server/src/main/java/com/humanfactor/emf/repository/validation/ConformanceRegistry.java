package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.validate.ModelValidator;

import java.util.Optional;

/**
 * The server's opt-in, per-project map from a project id to the {@link ModelValidator} that governs it — the seam that
 * lets the trust boundary enforce metamodel conformance without the server itself knowing any metamodel (ADR 0013,
 * step 4). The server stays <b>metamodel-agnostic</b>: it holds a {@code ConformanceRegistry}, not a Rubric or an EMF
 * package. The concrete validator (e.g. a {@code RubricValidator}) is supplied by whoever assembles the server — a
 * module that <em>may</em> depend on a metamodel binding — and registered against the projects it governs.
 *
 * <p>Returning {@link Optional#empty()} for a project means "not schema-governed": the commit is subject only to the
 * structural {@link CommitValidator}, exactly as before. This is why server-side conformance is opt-in per project and
 * off by default ({@link #EMPTY}); a project only gains schema enforcement once a validator is registered for it,
 * which also bounds the per-commit cost to governed projects.
 */
@FunctionalInterface
public interface ConformanceRegistry {

    /** The schema validator governing {@code projectId}, or empty when the project is not schema-governed. */
    Optional<ModelValidator> validatorFor(String projectId);

    /** No project is governed — the metamodel-agnostic default. */
    ConformanceRegistry EMPTY = projectId -> Optional.empty();
}
