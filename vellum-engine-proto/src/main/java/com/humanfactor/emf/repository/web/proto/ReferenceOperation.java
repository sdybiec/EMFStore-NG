package com.humanfactor.emf.repository.web.proto;

/** A reference edit; bidirectional ones carry an opposite feature the reservation logic reasons about. */
public interface ReferenceOperation extends Operation {

    boolean bidirectional();

    /** The opposite reference feature name, or {@code null} if unidirectional. */
    String oppositeFeature();
}
