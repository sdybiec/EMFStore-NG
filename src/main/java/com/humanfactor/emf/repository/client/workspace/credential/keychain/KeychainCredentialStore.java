package com.humanfactor.emf.repository.client.workspace.credential.keychain;

import com.humanfactor.emf.repository.client.workspace.credential.CredentialStore;
import com.humanfactor.emf.repository.client.workspace.credential.Secret;
import java.util.Optional;

/** OS-keychain binding — the preferred production CredentialStore; provided optional dep (spec §13.3, A.4). */
public final class KeychainCredentialStore implements CredentialStore {

    private final NativeKeychain keychain;

    public KeychainCredentialStore(NativeKeychain keychain) { this.keychain = keychain; }

    @Override public void store(String serverId, String username, Secret secret) {
        throw new UnsupportedOperationException("stub: KeychainCredentialStore.store — spec §13.3");
    }
    @Override public Optional<Secret> load(String serverId, String username) {
        throw new UnsupportedOperationException("stub: KeychainCredentialStore.load — spec §13.3");
    }
    @Override public void delete(String serverId, String username) {
        throw new UnsupportedOperationException("stub: KeychainCredentialStore.delete — spec §13.3");
    }
}
