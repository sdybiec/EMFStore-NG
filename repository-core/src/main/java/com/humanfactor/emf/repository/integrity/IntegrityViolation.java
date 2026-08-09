package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.List;

/**
 * A model-integrity violation — a soft conflict surfaced as a warning (spec §8.5). It
 * names the constraint, a human-readable message, and the elements involved.
 */
public record IntegrityViolation(String constraint, String message, List<ModelElementId> elements) {

    public IntegrityViolation {
        elements = List.copyOf(elements);
    }
}
