package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.api.admin.UserAccount;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.CredentialStore;
import com.humanfactor.emf.repository.security.PasswordHasher;
import com.humanfactor.emf.repository.security.PasswordPolicy;
import com.humanfactor.emf.repository.security.StoredCredential;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * User-lifecycle management for the {@code local} provider (spec §10, §13; ADR&nbsp;0003 Phase&nbsp;2): the
 * operator-tier create / reset / enable-disable / delete surface plus self-service password change, over a
 * {@link CredentialStore} and {@link PasswordHasher}. The <em>operator gating and audit</em> live one layer up in
 * {@link com.humanfactor.emf.repository.admin.AdminControlApi AdminControlApi}; this class is the pure mechanism,
 * so it is testable without sessions or HTTP.
 *
 * <p>Every change that could leave a stale session valid — a password change or reset, a disable, a delete —
 * calls the injected <b>session revoker</b> (bound to {@code SessionManager::revokeUser}) so outstanding sessions
 * for that user are invalidated at once; in fleet mode over a shared session store that is immediate on every
 * node. Every <em>new</em> password (create, reset, change) is first checked against the injected
 * {@link PasswordPolicy} (default {@link PasswordPolicy#NONE}). Passwords are taken as {@code char[]}; callers own
 * the arrays and clear them after the call.
 */
public final class LocalUserAdmin {

    private final CredentialStore store;
    private final PasswordHasher hasher;
    private final Consumer<String> revokeSessions;
    private final PasswordPolicy policy;

    public LocalUserAdmin(CredentialStore store, PasswordHasher hasher, Consumer<String> revokeSessions) {
        this(store, hasher, revokeSessions, PasswordPolicy.NONE);
    }

    public LocalUserAdmin(CredentialStore store, PasswordHasher hasher, Consumer<String> revokeSessions,
                          PasswordPolicy policy) {
        this.store = Objects.requireNonNull(store, "store");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
        this.revokeSessions = Objects.requireNonNull(revokeSessions, "revokeSessions");
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    /** Creates an enabled user; rejects a blank name, a duplicate, or a password the policy refuses. */
    public void create(String username, char[] password) {
        requireName(username);
        if (store.find(username).isPresent()) {
            throw new IllegalStateException("user already exists: " + username);
        }
        policy.validate(password);
        store.put(new StoredCredential(username, hasher.hash(password), true));
    }

    /** Administratively sets a user's password (no old-password check), preserving enabled state; revokes sessions. */
    public void resetPassword(String username, char[] newPassword) {
        StoredCredential existing = existing(username);
        policy.validate(newPassword);
        store.put(new StoredCredential(username, hasher.hash(newPassword), existing.enabled()));
        revokeSessions.accept(username);
    }

    /** Self-service password change: verifies the old password, then sets the new one; revokes sessions. */
    public void changePassword(String username, char[] oldPassword, char[] newPassword) {
        StoredCredential existing = existing(username);
        if (!hasher.verify(oldPassword, existing.verifier())) {
            throw new AuthenticationException("current password is incorrect");
        }
        policy.validate(newPassword);
        store.put(new StoredCredential(username, hasher.hash(newPassword), existing.enabled()));
        revokeSessions.accept(username);
    }

    /** Enables or disables a user; disabling also revokes the user's sessions. */
    public void setEnabled(String username, boolean enabled) {
        StoredCredential existing = existing(username);
        store.put(new StoredCredential(username, existing.verifier(), enabled));
        if (!enabled) {
            revokeSessions.accept(username);
        }
    }

    /** Deletes a user and revokes their sessions; rejects an unknown user. */
    public void delete(String username) {
        existing(username);
        store.remove(username);
        revokeSessions.accept(username);
    }

    /** All users (username + enabled), name-sorted, carrying no password material. */
    public List<UserAccount> list() {
        List<UserAccount> out = new ArrayList<>();
        for (String username : new TreeSet<>(store.usernames())) {
            store.find(username).ifPresent(c -> out.add(new UserAccount(c.username(), c.enabled())));
        }
        return out;
    }

    private StoredCredential existing(String username) {
        return store.find(username).orElseThrow(() -> new NoSuchElementException("no such user: " + username));
    }

    private static void requireName(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
    }
}
