package com.humanfactor.emf.repository.client.workspace.credential;

import com.humanfactor.emf.repository.crypto.AesGcmPayloadCipher;
import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.PayloadCipher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P1 (spec §13.3, §13.5): secrets are encrypted at rest; only ciphertext hits disk. */
class EncryptedFileCredentialStoreTest {

    private static PayloadCipher cipher() throws GeneralSecurityException {
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(128);
        SecretKey key = kg.generateKey();
        return new AesGcmPayloadCipher(key);
    }

    @Test void roundTripsThroughAnEncryptedFile(@TempDir Path dir) throws Exception {
        CredentialStore store = new EncryptedFileCredentialStore(dir, cipher());
        store.store("prod", "scott", new Secret("hunter2".toCharArray()));
        assertEquals("hunter2", new String(store.load("prod", "scott").orElseThrow().value()));
    }

    @Test void missingEntryIsEmpty(@TempDir Path dir) throws Exception {
        CredentialStore store = new EncryptedFileCredentialStore(dir, cipher());
        assertTrue(store.load("prod", "nobody").isEmpty());
    }

    @Test void plaintextNeverTouchesDisk(@TempDir Path dir) throws Exception {
        new EncryptedFileCredentialStore(dir, cipher())
                .store("prod", "scott", new Secret("hunter2".toCharArray()));
        byte[] needle = "hunter2".getBytes(StandardCharsets.UTF_8);
        for (Path f : Files.newDirectoryStream(dir)) {
            assertFalse(contains(Files.readAllBytes(f), needle), "plaintext secret found on disk");
        }
    }

    @Test void wrongKeyIsRejectedNotSilentlyWrong(@TempDir Path dir) throws Exception {
        new EncryptedFileCredentialStore(dir, cipher())
                .store("prod", "scott", new Secret("hunter2".toCharArray()));
        CredentialStore other = new EncryptedFileCredentialStore(dir, cipher()); // different key
        assertThrows(CipherException.class, () -> other.load("prod", "scott"));
    }

    @Test void deleteRemovesTheFile(@TempDir Path dir) throws Exception {
        CredentialStore store = new EncryptedFileCredentialStore(dir, cipher());
        store.store("prod", "scott", new Secret("hunter2".toCharArray()));
        store.delete("prod", "scott");
        assertTrue(store.load("prod", "scott").isEmpty());
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) if (haystack[i + j] != needle[j]) continue outer;
            return true;
        }
        return false;
    }
}
