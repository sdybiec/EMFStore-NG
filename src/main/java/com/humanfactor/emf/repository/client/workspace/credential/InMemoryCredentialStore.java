package com.humanfactor.emf.repository.client.workspace.credential;

import java.util.Optional;

/** Test/embedded default: process-only, never written to disk (spec §13.3). */
public final class InMemoryCredentialStore implements CredentialStore {
    @Override public void store(String serverId, String username, Secret secret) {
        throw new UnsupportedOperationException("stub: InMemoryCredentialStore.store — spec §13.3");
    }
    @Override public Optional<Secret> load(String serverId, String username) {
        throw new UnsupportedOperationException("stub: InMemoryCredentialStore.load — spec §13.3");
    }
    @Override public void delete(String serverId, String username) {
        throw new UnsupportedOperationException("stub: InMemoryCredentialStore.delete — spec §13.3");
    }
}
