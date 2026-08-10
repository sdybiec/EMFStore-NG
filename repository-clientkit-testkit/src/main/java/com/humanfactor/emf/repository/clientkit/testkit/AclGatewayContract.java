package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.acl.AclGateway;
import com.humanfactor.emf.repository.security.Role;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The behavioural contract every {@link AclGateway} must satisfy (ADR 0004 conformance TCK). Extend it, return the
 * implementation under test from {@link #gateway()} (the caller must already ADMINISTER {@link #projectId()}), and
 * the same cases pin the fake and the production {@code HttpAclGateway} to identical grant/replace/revoke behaviour.
 */
public abstract class AclGatewayContract {

    /** The implementation under test; the caller has ADMINISTER on {@link #projectId()}. Same instance per test. */
    protected abstract AclGateway gateway();

    /** A project the caller may administer. */
    protected abstract String projectId();

    @Test
    void grantThenListReflectsTheGrant() {
        gateway().grantRole(projectId(), "bob", Role.WRITER);
        assertEquals(Role.WRITER, gateway().listGrants(projectId()).get("bob"));
    }

    @Test
    void grantReplacesAnExistingRole() {
        gateway().grantRole(projectId(), "bob", Role.READER);
        gateway().grantRole(projectId(), "bob", Role.ADMIN);
        assertEquals(Role.ADMIN, gateway().listGrants(projectId()).get("bob"), "a re-grant replaces the role");
    }

    @Test
    void revokeRemovesTheGrant() {
        gateway().grantRole(projectId(), "bob", Role.WRITER);
        gateway().revokeRole(projectId(), "bob");
        assertFalse(gateway().listGrants(projectId()).containsKey("bob"));
    }
}
