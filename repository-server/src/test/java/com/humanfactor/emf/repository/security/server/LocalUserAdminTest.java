package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.api.admin.UserAccount;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.BasicPasswordPolicy;
import com.humanfactor.emf.repository.security.InMemoryCredentialStore;
import com.humanfactor.emf.repository.security.Pbkdf2PasswordHasher;
import com.humanfactor.emf.repository.security.WeakPasswordException;

import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The local user-lifecycle mechanism ({@link LocalUserAdmin}, ADR&nbsp;0003 Phase&nbsp;2): create/reset/change/
 * enable/delete/list over a real hasher and store, and — critically — that every change which could strand a
 * session fires the injected revoker with the affected username.
 */
class LocalUserAdminTest {

    private InMemoryCredentialStore store;
    private Pbkdf2PasswordHasher hasher;
    private List<String> revoked;
    private LocalUserAdmin admin;

    @BeforeEach
    void setUp() {
        store = new InMemoryCredentialStore();
        hasher = new Pbkdf2PasswordHasher(1_000, null);
        revoked = new ArrayList<>();
        admin = new LocalUserAdmin(store, hasher, revoked::add);
    }

    @Test
    void createsAndListsUsersWithoutLeakingVerifiers() {
        admin.create("alice", "pw".toCharArray());
        admin.create("bob", "pw".toCharArray());
        List<UserAccount> users = admin.list();
        assertEquals(List.of("alice", "bob"), users.stream().map(UserAccount::username).toList());
        assertTrue(users.get(0).enabled());
        assertTrue(revoked.isEmpty(), "creation strands no session");
    }

    @Test
    void createRejectsBlankAndDuplicateUsernames() {
        admin.create("alice", "pw".toCharArray());
        assertThrows(IllegalStateException.class, () -> admin.create("alice", "other".toCharArray()));
        assertThrows(IllegalArgumentException.class, () -> admin.create(" ", "pw".toCharArray()));
    }

    @Test
    void resetPasswordChangesTheVerifierAndRevokesSessions() {
        admin.create("alice", "old".toCharArray());
        String before = store.find("alice").orElseThrow().verifier();

        admin.resetPassword("alice", "new".toCharArray());

        String after = store.find("alice").orElseThrow().verifier();
        assertFalse(before.equals(after));
        assertTrue(hasher.verify("new".toCharArray(), after));
        assertEquals(List.of("alice"), revoked);
    }

    @Test
    void changePasswordRequiresTheCurrentPasswordAndRevokesOnSuccess() {
        admin.create("alice", "old".toCharArray());

        assertThrows(AuthenticationException.class,
                () -> admin.changePassword("alice", "wrong".toCharArray(), "new".toCharArray()));
        assertTrue(revoked.isEmpty(), "a failed change strands nothing");

        admin.changePassword("alice", "old".toCharArray(), "new".toCharArray());
        assertTrue(hasher.verify("new".toCharArray(), store.find("alice").orElseThrow().verifier()));
        assertEquals(List.of("alice"), revoked);
    }

    @Test
    void disablingRevokesButEnablingDoesNot() {
        admin.create("alice", "pw".toCharArray());

        admin.setEnabled("alice", false);
        assertFalse(store.find("alice").orElseThrow().enabled());
        assertEquals(List.of("alice"), revoked);

        revoked.clear();
        admin.setEnabled("alice", true);
        assertTrue(store.find("alice").orElseThrow().enabled());
        assertTrue(revoked.isEmpty(), "re-enabling strands no session");
    }

    @Test
    void deleteRemovesTheUserAndRevokesSessions() {
        admin.create("alice", "pw".toCharArray());
        admin.delete("alice");
        assertTrue(store.find("alice").isEmpty());
        assertEquals(List.of("alice"), revoked);
    }

    @Test
    void aConfiguredPolicyRejectsWeakPasswordsOnCreateChangeAndReset() {
        var strict = new LocalUserAdmin(store, hasher, revoked::add,
                new BasicPasswordPolicy(8, Set.of("password")));

        assertThrows(WeakPasswordException.class, () -> strict.create("alice", "short".toCharArray()));
        assertThrows(WeakPasswordException.class, () -> strict.create("alice", "password".toCharArray()));
        assertTrue(store.find("alice").isEmpty(), "a rejected create stores nothing");

        strict.create("alice", "long-enough".toCharArray());
        assertThrows(WeakPasswordException.class, () -> strict.resetPassword("alice", "weak".toCharArray()));
        assertThrows(WeakPasswordException.class,
                () -> strict.changePassword("alice", "long-enough".toCharArray(), "weak".toCharArray()));
        // The good original password survives the rejected changes.
        assertTrue(hasher.verify("long-enough".toCharArray(), store.find("alice").orElseThrow().verifier()));
    }

    @Test
    void operationsOnAnUnknownUserAreRejected() {
        assertThrows(RuntimeException.class, () -> admin.resetPassword("ghost", "pw".toCharArray()));
        assertThrows(RuntimeException.class, () -> admin.setEnabled("ghost", false));
        assertThrows(RuntimeException.class, () -> admin.delete("ghost"));
        assertTrue(revoked.isEmpty());
    }
}
