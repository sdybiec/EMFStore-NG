package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.AuthenticationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.CredentialStore;
import com.humanfactor.emf.repository.security.LoginThrottle;
import com.humanfactor.emf.repository.security.PasswordHasher;
import com.humanfactor.emf.repository.security.StoredCredential;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/**
 * The {@code local} authentication provider (spec §10; ADR&nbsp;0003): Vellum as its own username/password
 * identity provider. Verifies the presented {@link Credentials} against a {@link CredentialStore} using a
 * {@link PasswordHasher}, implementing the same {@link AuthenticationStrategy} SPI as the in-memory, LDAP, and
 * OIDC providers — so the server is unaware which is wired in. Unlike the in-memory default, passwords are stored
 * only as one-way, salted hashes and are compared in constant time.
 *
 * <p>On a successful login whose stored verifier is below the hasher's current target
 * ({@link PasswordHasher#needsRehash}), the verifier is transparently re-hashed and saved — so raising the work
 * factor upgrades accounts on next login rather than by mass reset. A login for an <em>unknown</em> user still
 * performs a hash against a throwaway verifier, so its timing matches a real user's and the store cannot be
 * enumerated by response time; wrong-password and unknown-user both fail with the same generic message. A
 * disabled account is reported as such only <em>after</em> its password verifies, so the fact of disablement
 * leaks to no one but the account owner.
 *
 * <p>An optional {@link LoginThrottle} (ADR&nbsp;0003 Phase&nbsp;3) rate-limits failures: a locked subject is
 * rejected before the password is checked, each failed attempt is recorded, and a success clears the count.
 * Default {@link LoginThrottle#NONE} (no throttling).
 */
public final class LocalPasswordAuthenticationStrategy implements AuthenticationStrategy {

    private final CredentialStore store;
    private final PasswordHasher hasher;
    private final LoginThrottle throttle;
    private final String dummyVerifier;

    public LocalPasswordAuthenticationStrategy(CredentialStore store, PasswordHasher hasher) {
        this(store, hasher, LoginThrottle.NONE);
    }

    public LocalPasswordAuthenticationStrategy(CredentialStore store, PasswordHasher hasher, LoginThrottle throttle) {
        this.store = Objects.requireNonNull(store, "store");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
        this.throttle = Objects.requireNonNull(throttle, "throttle");
        // A throwaway verifier so an unknown-user login does the same KDF work as a real one.
        this.dummyVerifier = hasher.hash("\0no-such-user\0".toCharArray());
    }

    @Override
    public String authenticate(Credentials credentials) {
        String username = credentials.username();
        String password = credentials.password();
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            throw new AuthenticationException("invalid credentials");
        }
        char[] presented = password.toCharArray();
        try {
            if (throttle.isLocked(username)) {
                throw new AuthenticationException("account temporarily locked after repeated failures");
            }
            Optional<StoredCredential> found = store.find(username);
            if (found.isEmpty()) {
                hasher.verify(presented, dummyVerifier); // equalize timing; result ignored
                throttle.recordFailure(username);
                throw new AuthenticationException("invalid credentials");
            }
            StoredCredential credential = found.get();
            if (!hasher.verify(presented, credential.verifier())) {
                throttle.recordFailure(username);
                throw new AuthenticationException("invalid credentials");
            }
            if (!credential.enabled()) {
                throw new AuthenticationException("account is disabled: " + username);
            }
            throttle.recordSuccess(username);
            if (hasher.needsRehash(credential.verifier())) {
                store.put(new StoredCredential(username, hasher.hash(presented), true));
            }
            return username;
        } finally {
            Arrays.fill(presented, '\0');
        }
    }
}
