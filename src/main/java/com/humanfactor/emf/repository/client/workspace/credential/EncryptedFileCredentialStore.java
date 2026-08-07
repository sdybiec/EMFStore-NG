package com.humanfactor.emf.repository.client.workspace.credential;

import com.humanfactor.emf.repository.crypto.PayloadCipher;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Fallback binding: each secret sealed with a {@link PayloadCipher} (AES-GCM) and written to its own
 * file under {@code dir} (spec §13.3). The plaintext secret never touches disk; only ciphertext does.
 */
public final class EncryptedFileCredentialStore implements CredentialStore {

    private final Path dir;
    private final PayloadCipher cipher;

    public EncryptedFileCredentialStore(Path dir, PayloadCipher cipher) {
        this.dir = dir;
        this.cipher = cipher;
    }

    @Override public void store(String serverId, String username, Secret secret) {
        byte[] plaintext = toBytes(secret.value());
        try {
            Files.createDirectories(dir);
            Files.write(fileFor(serverId, username), cipher.seal(plaintext));
        } catch (IOException e) {
            throw new CredentialStoreException("could not write credential", e);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    @Override public Optional<Secret> load(String serverId, String username) {
        Path file = fileFor(serverId, username);
        if (!Files.exists(file)) return Optional.empty();
        try {
            byte[] plaintext = cipher.open(Files.readAllBytes(file));
            return Optional.of(new Secret(toChars(plaintext)));
        } catch (IOException e) {
            throw new CredentialStoreException("could not read credential", e);
        }
    }

    @Override public void delete(String serverId, String username) {
        try {
            Files.deleteIfExists(fileFor(serverId, username));
        } catch (IOException e) {
            throw new CredentialStoreException("could not delete credential", e);
        }
    }

    private Path fileFor(String serverId, String username) {
        return dir.resolve(digest(InMemoryCredentialStore.key(serverId, username)) + ".cred");
    }

    private static String digest(String key) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] toBytes(char[] chars) {
        ByteBuffer bb = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars));
        byte[] out = new byte[bb.remaining()];
        bb.get(out);
        return out;
    }

    static char[] toChars(byte[] bytes) {
        CharBuffer cb = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bytes));
        char[] out = new char[cb.remaining()];
        cb.get(out);
        return out;
    }
}
