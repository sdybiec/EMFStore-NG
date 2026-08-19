package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import java.util.Optional;

/**
 * Resolves an imported metamodel id to its {@link Rubric}, so a validator can follow a qualified {@code alias:Type}
 * across metamodel boundaries (ADR 0013). A {@link Rubric} declares its {@code imports} as {@code alias → metamodelId};
 * the validator maps the alias to an id and asks the resolver for that Rubric.
 *
 * <p>Returning {@link Optional#empty()} means "I don't have that metamodel" — the validator then treats a qualified
 * type against it as unresolved (a violation under strict validation, skipped under lenient). The common single-Rubric
 * case needs no imports, so {@link #none()} is the default.
 */
@FunctionalInterface
public interface RubricResolver {

    /** The Rubric for {@code metamodelId}, or empty when this resolver does not know it. */
    Optional<Rubric> resolve(String metamodelId);

    /** A resolver that knows no imported metamodels — the default for a self-contained Rubric. */
    static RubricResolver none() {
        return metamodelId -> Optional.empty();
    }
}
