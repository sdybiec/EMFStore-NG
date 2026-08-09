package com.humanfactor.emf.repository.security;

/**
 * A guarded service action and the minimum {@link Role} it requires (spec §10):
 * read/checkout/history/diff → READER; commit/update/sync → WRITER;
 * share/delete/manage-permissions → ADMIN.
 */
public enum Action {

    READ(Role.READER),
    WRITE(Role.WRITER),
    ADMINISTER(Role.ADMIN);

    private final Role requiredRole;

    Action(Role requiredRole) {
        this.requiredRole = requiredRole;
    }

    public Role requiredRole() {
        return requiredRole;
    }
}
