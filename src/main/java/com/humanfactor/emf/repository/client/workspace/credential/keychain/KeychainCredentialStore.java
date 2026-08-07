package com.humanfactor.emf.repository.client.workspace.credential.keychain;

import com.humanfactor.emf.repository.client.workspace.credential.CredentialStore;
import com.humanfactor.emf.repository.client.workspace.credential.Secret;
import java.util.Optional;

/**
 * OS-keychain binding — the preferred production CredentialStore; provided optional dep (spec §13.3, A.4).
 * Delegates to a {@link NativeKeychain} seam so the platform library stays swappable and testable.
 */
public final class KeychainCredentialStore implements CredentialStore {

    /** Service namespace under which entries are filed in the OS store. */
    public static final String SERVICE = "vellum";

    private final NativeKeychain keychain;

    public KeychainCredentialStore(NativeKeychain keychain) { this.keychain = keychain; }

    static String account(String serverId, String username) {
        return serverId + "/" + username;
    }

    @Override public void store(String serverId, String username, Secret secret) {
        keychain.set(SERVICE, account(serverId, username), secret.value());
    }

    @Override public Optional<Secret> load(String serverId, String username) {
        return keychain.get(SERVICE, account(serverId, username)).map(Secret::new);
    }

    @Override public void delete(String serverId, String username) {
        keychain.remove(SERVICE, account(serverId, username));
    }
}
