package com.humanfactor.emf.repository.clientkit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server-binding contract the workbench's server-sync actions rely on. Commit / Update / Sync are gated on
 * {@link ProjectState#isOnServer()} (in the RCP: the {@code onServer} property tester and the handler guards): a
 * {@link ProjectState#LOCAL} project has never been shared, so it exists on no server and those actions are disabled —
 * committing it would send the change set to the connected server, where the project does not exist, and fail with a
 * raw {@code access denied … may not WRITE}. A {@link ProjectState#SHARED} or {@link ProjectState#CHECKED_OUT} project
 * is on a server, so they apply. This pins that mapping so the gate cannot silently regress.
 */
class ProjectStateTest {

    @Test
    void localIsNotOnServer() {
        assertFalse(ProjectState.LOCAL.isOnServer(),
                "a local, never-shared project is on no server — Commit/Update/Sync must be disabled for it");
    }

    @Test
    void sharedAndCheckedOutAreOnServer() {
        assertTrue(ProjectState.SHARED.isOnServer(), "a shared project exists on a server");
        assertTrue(ProjectState.CHECKED_OUT.isOnServer(), "a checked-out project came from a server");
    }
}
