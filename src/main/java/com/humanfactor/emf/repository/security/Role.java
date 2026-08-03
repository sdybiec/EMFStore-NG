package com.humanfactor.emf.repository.security;

/**
 * Per-project role in the default ACL model (spec §10). Roles are ranked and cumulative:
 * {@code ADMIN} ⊇ {@code WRITER} ⊇ {@code READER}.
 */
public enum Role {

    READER(0), WRITER(1), ADMIN(2);

    private final int rank;

    Role(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    /** Whether this role is at least as strong as {@code required}. */
    public boolean satisfies(Role required) {
        return rank >= required.rank;
    }
}
