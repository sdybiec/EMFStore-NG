package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

/**
 * A Rubric document that is not well-formed — a structural violation the meta-schema would reject
 * ({@code docs/design/rubric.schema.json}), or a semantic one it cannot express (an unresolved type reference, an
 * inheritance cycle, a duplicated feature name). Thrown by {@link RubricParser}; the message names the offending path.
 */
public final class RubricException extends RuntimeException {

    public RubricException(String message) {
        super(message);
    }
}
