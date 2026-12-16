package com.humanfactor.emf.repository.model;

/**
 * Which features of which classes contain their targets, for a model that cannot say so itself.
 *
 * <p>A live EMF model knows its containment and answers {@link Project#containsThrough} from its {@code EClass}. A
 * plain project stores ids and knows nothing of the kind, so a merge on one composed two users' legal moves into a
 * containment loop and committed it: X moved under Y by one user and Y under X by the other. Given these facts, the
 * merge's overlay answers the question the way a live model does, and the merge drops the kept local move that would
 * close the loop, as it already did for live models. The facts come from the project's conformance schema, which has
 * carried containment since the server began validating structure (ADR 0021: the merge is the reader, and a loop at
 * head is the failure without it).
 */
@FunctionalInterface
public interface ContainmentFacts {

    /** No containment known: the answer a plain project gives, and every merge's before this existed. */
    ContainmentFacts NONE = (type, feature) -> false;

    /** Whether {@code feature} of an element of class {@code type} contains its targets. */
    boolean containsThrough(String type, String feature);
}
