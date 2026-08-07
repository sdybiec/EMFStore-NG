package com.humanfactor.emf.repository.client.workspace.credential;

import java.nio.file.Path;
import java.util.Optional;

/**
 * Fallback binding: AES-GCM sealed file via the reused PayloadCipher (spec §13.3).
 * Passphrase- and machine-key variants; honest residual-risk note in the spec.
 */
public final class EncryptedFileCredentialStore implements CredentialStore {

    private final Path dir;

    public EncryptedFileCredentialStore(Path dir) { this.dir = dir; }

    @Override public void store(String serverId, String username, Secret secret) {
        throw new UnsupportedOperationException("stub: EncryptedFileCredentialStore.store — spec §13.3");
    }
    @Override public Optional<Secret> load(String serverId, String username) {
        throw new UnsupportedOperationException("stub: EncryptedFileCredentialStore.load — spec §13.3");
    }
    @Override public void delete(String serverId, String username) {
        throw new UnsupportedOperationException("stub: EncryptedFileCredentialStore.delete — spec §13.3");
    }
}
