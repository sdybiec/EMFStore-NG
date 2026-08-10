package com.humanfactor.emf.repository.version;

import java.io.Serializable;

/**
 * Identifier of a stored version — a node in the version tree (spec §4.3).
 *
 * <p>Minimal value type introduced here for a {@code ProjectSpace}'s base version;
 * the full version tree, branches and snapshots arrive in Phase 2.
 */
public record VersionId(String value) implements Serializable {
    private static final long serialVersionUID = 1L;

    public VersionId {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("VersionId must be non-empty");
        }
    }

    public static VersionId of(String value) {
        return new VersionId(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
