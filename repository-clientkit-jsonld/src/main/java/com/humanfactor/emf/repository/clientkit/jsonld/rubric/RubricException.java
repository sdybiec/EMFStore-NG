package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

/**
 * A Rubric document that is not well-formed — a structural violation the meta-schema would reject
 * ({@code docs/design/rubric.schema.json}), or a semantic one it cannot express (an unresolved type reference, an
 * inheritance cycle, a duplicated feature name). Thrown by {@link RubricParser}; the message names the offending path.
 */
public final class RubricException extends RuntimeException {

    /**
     * Pinned to the value the JVM had been computing, so declaring an identity here changes nothing that already
     * exists on a wire or in a file.
     *
     * <p>Serializable only by inheritance — every {@link RuntimeException} is — and nothing writes this class to
     * storage, so unlike the operation taxonomy it carries the fragility without the exposure. It is pinned anyway
     * for one reason: an undeclared identity is a hash over the class's own member signatures, which makes "adding
     * a method to an exception" a thing whose safety depends on knowing every place instances of it might have
     * been serialized. Pinning removes the question rather than answering it each time.
     *
     * <p>Recovered rather than chosen, on the same principle as the durable classes: an invented value would be a
     * bet that nothing anywhere has ever serialized this, and the recovered one needs no such bet.
     */
    private static final long serialVersionUID = -7146344100366792324L;

    public RubricException(String message) {
        super(message);
    }
}
