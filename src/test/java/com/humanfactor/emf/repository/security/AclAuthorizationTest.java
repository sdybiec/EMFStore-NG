package com.humanfactor.emf.repository.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AclAuthorizationTest {

    private static final String P = "proj";

    private Session sessionFor(String user) {
        return new Session(SessionId.create(), user, 0, Long.MAX_VALUE);
    }

    @Test
    void readerMayReadButNotWrite() {
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        acl.grant(P, "r", Role.READER);
        Session r = sessionFor("r");
        assertDoesNotThrow(() -> acl.authorize(r, P, Action.READ));
        assertThrows(AccessDeniedException.class, () -> acl.authorize(r, P, Action.WRITE));
    }

    @Test
    void writerMayWriteButNotAdminister() {
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        acl.grant(P, "w", Role.WRITER);
        Session w = sessionFor("w");
        assertDoesNotThrow(() -> acl.authorize(w, P, Action.WRITE));
        assertDoesNotThrow(() -> acl.authorize(w, P, Action.READ)); // cumulative
        assertThrows(AccessDeniedException.class, () -> acl.authorize(w, P, Action.ADMINISTER));
    }

    @Test
    void adminMayDoEverythingAndOwnerGrantIsAdmin() {
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        acl.grantOwner(P, "owner");
        Session owner = sessionFor("owner");
        assertDoesNotThrow(() -> acl.authorize(owner, P, Action.READ));
        assertDoesNotThrow(() -> acl.authorize(owner, P, Action.WRITE));
        assertDoesNotThrow(() -> acl.authorize(owner, P, Action.ADMINISTER));
    }

    @Test
    void unknownUserIsDenied() {
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        assertThrows(AccessDeniedException.class,
                () -> acl.authorize(sessionFor("stranger"), P, Action.READ));
    }
}
