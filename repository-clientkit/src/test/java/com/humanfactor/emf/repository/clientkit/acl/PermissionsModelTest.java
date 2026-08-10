package com.humanfactor.emf.repository.clientkit.acl;

import com.humanfactor.emf.repository.security.Role;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless coverage of {@link PermissionsModel} (drill-down {@code vellum-rcp-local-server-and-acl.md}, Part B):
 * listing, granting, revoking, and — the key rule — the last-admin invariant.
 */
class PermissionsModelTest {

    private static PermissionsModel model(FakeAclGateway gateway) {
        PermissionsModel model = new PermissionsModel(gateway, "P");
        model.refresh();
        return model;
    }

    @Test
    void refreshLoadsGrantsAndCountsAdmins() {
        FakeAclGateway gateway = new FakeAclGateway(Map.of("alice", Role.ADMIN, "bob", Role.READER));
        PermissionsModel model = model(gateway);
        assertEquals(2, model.grants().size());
        assertEquals(1, model.adminCount());
    }

    @Test
    void grantAddsAndFires() {
        FakeAclGateway gateway = new FakeAclGateway(Map.of("alice", Role.ADMIN));
        PermissionsModel model = model(gateway);
        int[] fired = {0};
        model.addChangeListener(() -> fired[0]++);

        model.grant("carol", Role.WRITER);

        assertEquals(Role.WRITER, model.grants().get("carol"));
        assertEquals(Role.WRITER, gateway.backing.get("carol"));
        assertEquals(1, fired[0]);
    }

    @Test
    void revokeNonAdminIsAllowed() {
        FakeAclGateway gateway = new FakeAclGateway(Map.of("alice", Role.ADMIN, "bob", Role.WRITER));
        PermissionsModel model = model(gateway);
        model.revoke("bob");
        assertFalse(model.grants().containsKey("bob"));
        assertFalse(gateway.backing.containsKey("bob"));
    }

    @Test
    void revokingTheLastAdminIsRejected() {
        FakeAclGateway gateway = new FakeAclGateway(Map.of("alice", Role.ADMIN, "bob", Role.READER));
        PermissionsModel model = model(gateway);

        assertFalse(model.canRevoke("alice"));
        assertThrows(LastAdminException.class, () -> model.revoke("alice"));
        assertEquals(Role.ADMIN, model.grants().get("alice"), "grant unchanged after rejection");
        assertTrue(gateway.backing.containsKey("alice"), "gateway not called");
    }

    @Test
    void demotingTheLastAdminIsRejected() {
        FakeAclGateway gateway = new FakeAclGateway(Map.of("alice", Role.ADMIN));
        PermissionsModel model = model(gateway);

        assertFalse(model.canChangeTo("alice", Role.READER));
        assertThrows(LastAdminException.class, () -> model.grant("alice", Role.READER));
        assertEquals(Role.ADMIN, model.grants().get("alice"));
    }

    @Test
    void withTwoAdminsEitherCanBeRevoked() {
        FakeAclGateway gateway = new FakeAclGateway(Map.of("alice", Role.ADMIN, "bob", Role.ADMIN));
        PermissionsModel model = model(gateway);

        assertTrue(model.canRevoke("alice"));
        model.revoke("alice");
        assertEquals(1, model.adminCount());
        assertFalse(model.canRevoke("bob"), "now bob is the last admin");
    }

    @Test
    void promotingKeepsInvariantSatisfied() {
        FakeAclGateway gateway = new FakeAclGateway(Map.of("alice", Role.ADMIN, "bob", Role.READER));
        PermissionsModel model = model(gateway);
        model.grant("bob", Role.ADMIN);
        assertEquals(2, model.adminCount());
    }

    /** In-memory {@link AclGateway} whose backing map is inspectable. */
    private static final class FakeAclGateway implements AclGateway {
        final Map<String, Role> backing = new LinkedHashMap<>();

        FakeAclGateway(Map<String, Role> initial) {
            backing.putAll(initial);
        }

        @Override public Map<String, Role> listGrants(String projectId) {
            return new LinkedHashMap<>(backing);
        }

        @Override public void grantRole(String projectId, String username, Role role) {
            backing.put(username, role);
        }

        @Override public void revokeRole(String projectId, String username) {
            backing.remove(username);
        }
    }
}
