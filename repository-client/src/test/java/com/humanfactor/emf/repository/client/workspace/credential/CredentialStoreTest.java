package com.humanfactor.emf.repository.client.workspace.credential;

import com.humanfactor.emf.repository.client.workspace.credential.keychain.KeychainCredentialStore;
import com.humanfactor.emf.repository.client.workspace.credential.keychain.NativeKeychain;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P1 (spec §13.3): common CredentialStore behavior across the in-memory and keychain bindings. */
class CredentialStoreTest {

    private static String secretOf(CredentialStore s, String server, String user) {
        return new String(s.load(server, user).orElseThrow().value());
    }

    private static void roundTrips(CredentialStore store) {
        store.store("prod", "scott", new Secret("hunter2".toCharArray()));
        assertEquals("hunter2", secretOf(store, "prod", "scott"));
    }

    private static void isolatesByServerAndUser(CredentialStore store) {
        store.store("prod", "scott", new Secret("A".toCharArray()));
        assertTrue(store.load("prod", "alice").isEmpty());   // different user
        assertTrue(store.load("stage", "scott").isEmpty());  // different server
    }

    private static void deleteRemoves(CredentialStore store) {
        store.store("prod", "scott", new Secret("A".toCharArray()));
        store.delete("prod", "scott");
        assertTrue(store.load("prod", "scott").isEmpty());
    }

    private static void rotationOverwrites(CredentialStore store) {
        store.store("prod", "scott", new Secret("old".toCharArray()));
        store.store("prod", "scott", new Secret("new".toCharArray()));  // rotation, no retry loop
        assertEquals("new", secretOf(store, "prod", "scott"));
    }

    @Test void inMemory() {
        roundTrips(new InMemoryCredentialStore());
        isolatesByServerAndUser(new InMemoryCredentialStore());
        deleteRemoves(new InMemoryCredentialStore());
        rotationOverwrites(new InMemoryCredentialStore());
    }

    @Test void keychain() {
        roundTrips(new KeychainCredentialStore(new FakeKeychain()));
        isolatesByServerAndUser(new KeychainCredentialStore(new FakeKeychain()));
        deleteRemoves(new KeychainCredentialStore(new FakeKeychain()));
        rotationOverwrites(new KeychainCredentialStore(new FakeKeychain()));
    }

    @Test void keychainDelegatesToNativeStore() {
        FakeKeychain native0 = new FakeKeychain();
        new KeychainCredentialStore(native0).store("prod", "scott", new Secret("x".toCharArray()));
        // filed under the "vellum" service, account "prod/scott" — proves delegation, not local storage
        assertTrue(native0.get(KeychainCredentialStore.SERVICE, "prod/scott").isPresent());
    }

    /** In-memory stand-in for the OS keychain seam. */
    private static final class FakeKeychain implements NativeKeychain {
        private final Map<String, char[]> store = new HashMap<>();
        private static String k(String service, String account) { return service + "|" + account; }
        @Override public void set(String service, String account, char[] secret) { store.put(k(service, account), secret); }
        @Override public Optional<char[]> get(String service, String account) { return Optional.ofNullable(store.get(k(service, account))); }
        @Override public void remove(String service, String account) { store.remove(k(service, account)); }
    }
}
