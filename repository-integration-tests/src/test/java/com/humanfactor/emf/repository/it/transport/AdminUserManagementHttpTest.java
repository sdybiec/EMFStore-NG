package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.admin.AdminControlApi;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.api.admin.UserAccount;
import com.humanfactor.emf.repository.security.InMemoryCredentialStore;
import com.humanfactor.emf.repository.security.Pbkdf2PasswordHasher;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.security.StoredCredential;
import com.humanfactor.emf.repository.security.server.LocalPasswordAuthenticationStrategy;
import com.humanfactor.emf.repository.security.server.LocalUserAdmin;
import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.humanfactor.emf.repository.transport.http.server.AdminHttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end operator user administration over HTTP (ADR&nbsp;0003 Phase&nbsp;2): an {@link AdminHttpClient}
 * drives the {@code /admin/users*} routes of {@link AdminHttpServer} against a live {@code local} provider —
 * create/list/reset/enable, self-service change — proving the route + client + JSON contract and, crucially, that
 * a disable or password change revokes the affected user's sessions (login then fails).
 */
class AdminUserManagementHttpTest {

    private InMemoryCredentialStore store;
    private AdminHttpServer server;
    private AdminHttpClient operator;
    private URI baseUri;

    @BeforeEach
    void setUp() {
        store = new InMemoryCredentialStore();
        Pbkdf2PasswordHasher hasher = new Pbkdf2PasswordHasher(10_000, null);
        store.put(new StoredCredential("op", hasher.hash("op-pw".toCharArray()), true)); // the bootstrap operator
        SessionManager sessions = new SessionManager(new LocalPasswordAuthenticationStrategy(store, hasher));
        AdminControlApi api = new AdminControlApi(sessions, Set.of("op"), new InMemoryAuditLog())
                .withLocalUsers(new LocalUserAdmin(store, hasher, sessions::revokeUser));

        server = new AdminHttpServer(api, sessions, 0).start();
        baseUri = URI.create("http://localhost:" + server.port());
        operator = new AdminHttpClient(baseUri, HttpClient.newHttpClient());
        operator.login("op", "op-pw");
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private AdminHttpClient freshClient() {
        return new AdminHttpClient(baseUri, HttpClient.newHttpClient());
    }

    @Test
    void operatorCreatesAUserWhoCanThenLogIn() {
        operator.createUser("alice", "s3cret");

        assertTrue(operator.listUsers().stream()
                .anyMatch(u -> u.username().equals("alice") && u.enabled()));
        assertDoesNotThrow(() -> freshClient().login("alice", "s3cret"), "the created user authenticates");
    }

    @Test
    void disablingAUserRevokesTheirSessionAndBlocksLogin() {
        operator.createUser("alice", "s3cret");
        AdminHttpClient alice = freshClient();
        alice.login("alice", "s3cret");

        operator.setUserEnabled("alice", false);

        // The existing session was revoked (a self-service call on it now fails)...
        assertThrows(RuntimeException.class, () -> alice.changeOwnPassword("s3cret", "new"));
        // ...and a fresh login is refused while disabled.
        assertThrows(RuntimeException.class, () -> freshClient().login("alice", "s3cret"));

        // Re-enabling restores login.
        operator.setUserEnabled("alice", true);
        assertDoesNotThrow(() -> freshClient().login("alice", "s3cret"));
    }

    @Test
    void anOperatorResetRotatesThePasswordAndRevokesSessions() {
        operator.createUser("alice", "old");
        AdminHttpClient alice = freshClient();
        alice.login("alice", "old");

        operator.resetUserPassword("alice", "reset-pw");

        assertThrows(RuntimeException.class, () -> alice.changeOwnPassword("old", "x")); // old session revoked
        assertThrows(RuntimeException.class, () -> freshClient().login("alice", "old"));  // old password gone
        assertDoesNotThrow(() -> freshClient().login("alice", "reset-pw"));
    }

    @Test
    void selfServiceChangePasswordSwapsCredentialsAndLogsOutEverywhere() {
        operator.createUser("alice", "old");
        AdminHttpClient alice = freshClient();
        alice.login("alice", "old");

        alice.changeOwnPassword("old", "new");

        assertThrows(RuntimeException.class, () -> freshClient().login("alice", "old")); // old no longer valid
        assertDoesNotThrow(() -> freshClient().login("alice", "new"));
    }

    @Test
    void aRegularUserCannotUseOperatorUserAdmin() {
        operator.createUser("alice", "s3cret");
        AdminHttpClient alice = freshClient();
        alice.login("alice", "s3cret");

        assertThrows(RuntimeException.class, () -> alice.createUser("mallory", "pw"));
        assertThrows(RuntimeException.class, alice::listUsers);
    }
}
