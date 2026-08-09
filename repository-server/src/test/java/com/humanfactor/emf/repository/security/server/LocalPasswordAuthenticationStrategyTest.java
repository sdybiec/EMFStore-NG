package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.CredentialStore;
import com.humanfactor.emf.repository.security.InMemoryCredentialStore;
import com.humanfactor.emf.repository.security.InMemoryLoginThrottle;
import com.humanfactor.emf.repository.security.PasswordHasher;
import com.humanfactor.emf.repository.security.Pbkdf2PasswordHasher;
import com.humanfactor.emf.repository.security.StoredCredential;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code local} provider ({@link LocalPasswordAuthenticationStrategy}): success and every rejection path over
 * a real {@link Pbkdf2PasswordHasher} and an {@link InMemoryCredentialStore}, plus the rehash-on-login upgrade.
 */
class LocalPasswordAuthenticationStrategyTest {

    private CredentialStore store;
    private PasswordHasher hasher;
    private LocalPasswordAuthenticationStrategy strategy;

    @BeforeEach
    void setUp() {
        store = new InMemoryCredentialStore();
        hasher = new Pbkdf2PasswordHasher(1_000, null);
        strategy = new LocalPasswordAuthenticationStrategy(store, hasher);
        store.put(new StoredCredential("alice", hasher.hash("s3cret".toCharArray()), true));
    }

    private String authenticate(String user, String password) {
        return strategy.authenticate(new Credentials(user, password));
    }

    @Test
    void aValidLoginReturnsTheUsername() {
        assertEquals("alice", authenticate("alice", "s3cret"));
    }

    @Test
    void aWrongPasswordIsRejected() {
        assertThrows(AuthenticationException.class, () -> authenticate("alice", "wrong"));
    }

    @Test
    void anUnknownUserIsRejected() {
        assertThrows(AuthenticationException.class, () -> authenticate("mallory", "whatever"));
    }

    @Test
    void aDisabledAccountIsRejectedEvenWithTheRightPassword() {
        store.put(new StoredCredential("bob", hasher.hash("pw".toCharArray()), false));
        AuthenticationException e = assertThrows(AuthenticationException.class, () -> authenticate("bob", "pw"));
        assertTrue(e.getMessage().contains("disabled"), e.getMessage());
    }

    @Test
    void aBlankUsernameOrEmptyPasswordIsRejected() {
        assertThrows(AuthenticationException.class, () -> authenticate("", "s3cret"));
        assertThrows(AuthenticationException.class, () -> authenticate("alice", ""));
    }

    @Test
    void repeatedFailuresLockTheAccountEvenForTheCorrectPasswordUntilTheWindowElapses() {
        AtomicLong clock = new AtomicLong(0);
        var throttle = new InMemoryLoginThrottle(3, 1_000, 8_000, clock::get);
        var throttled = new LocalPasswordAuthenticationStrategy(store, hasher, throttle);

        for (int i = 0; i < 3; i++) {
            assertThrows(AuthenticationException.class,
                    () -> throttled.authenticate(new Credentials("alice", "wrong")));
        }
        // Now locked: even the CORRECT password is refused while the window is open.
        AuthenticationException locked = assertThrows(AuthenticationException.class,
                () -> throttled.authenticate(new Credentials("alice", "s3cret")));
        assertTrue(locked.getMessage().contains("locked"), locked.getMessage());

        // After the window elapses the correct password works again, and success clears the count.
        clock.set(1_000);
        assertEquals("alice", throttled.authenticate(new Credentials("alice", "s3cret")));
    }

    @Test
    void aSuccessfulLoginRehashesABelowTargetVerifier() {
        // Store a verifier at a lower work factor, then authenticate with a strategy whose target is higher.
        String weak = new Pbkdf2PasswordHasher(1_000, null).hash("s3cret".toCharArray());
        store.put(new StoredCredential("alice", weak, true));
        LocalPasswordAuthenticationStrategy stronger = new LocalPasswordAuthenticationStrategy(
                store, new Pbkdf2PasswordHasher(2_000, null));

        assertEquals("alice", stronger.authenticate(new Credentials("alice", "s3cret")));

        String upgraded = store.find("alice").orElseThrow().verifier();
        assertNotEquals(weak, upgraded, "the verifier was rehashed on login");
        assertTrue(upgraded.contains("i=2000"), upgraded);
        // The upgraded verifier still authenticates.
        assertEquals("alice", stronger.authenticate(new Credentials("alice", "s3cret")));
    }
}
