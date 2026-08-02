package com.humanfactor.emf.emfstore.integrity;

import com.humanfactor.emf.emfstore.model.ModelElementId;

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
