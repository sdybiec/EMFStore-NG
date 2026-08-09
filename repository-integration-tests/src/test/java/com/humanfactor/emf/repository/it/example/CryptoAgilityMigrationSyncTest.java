package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.AesGcmCipherSuite;
import com.humanfactor.emf.repository.crypto.ChaCha20CipherSuite;
import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.crypto.PayloadCipher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.h2.jdbcx.JdbcDataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The tutorial's crypto-agility story (spec §14.5): the encryption-at-rest layer is not welded to one
 * algorithm, so it can migrate the Gutenberg library from AES-GCM to ChaCha20-Poly1305 (or, one day, a
 * post-quantum suite) without downtime. Each key generation is bound to a {@link com.humanfactor.emf.repository.crypto.CipherSuite},
 * so migrating an algorithm is just rotating to a generation that uses a different suite: new writes seal
 * with the new algorithm, data already sealed with the old one still opens (its generation is retained), and
 * a re-encryption pass migrates everything so the old algorithm can be retired.
 *
 * <p>Runs in-process over H2, on the encryption-at-rest datastore setup.
 */
class CryptoAgilityMigrationSyncTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    /** projectId → tenant: the part before the first '-' ("penguin-library" → "penguin"). */
    private static final Function<String, String> TENANT_OF =
            projectId -> projectId.substring(0, projectId.indexOf('-'));

    private JdbcDataSource ds;
    private InMemoryTenantKeyring keyring;
    private JdbcPersistenceProvider provider;
    private RepositoryService service;

    @BeforeEach
    void encryptedDatastoreOnAesGcm() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:gutenberg-agility-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        keyring = new InMemoryTenantKeyring().withTenant("penguin", new AesGcmCipherSuite());
        provider = new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(keyring, TENANT_OF));
        service = new RepositoryService(provider);
    }

    @Test
    void newWritesUseTheNewAlgorithmWhileOldDataStillOpens() {
        assertEquals(AesGcmCipherSuite.ID, keyring.currentSuite("penguin").id());
        Version v0 = service.share("penguin-library", library(), log);           // AES-GCM
        Version v1 = service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("aes-gcm edit"), log);

        // Migrate the algorithm: rotate to a generation that seals under ChaCha20-Poly1305.
        keyring.rotate("penguin", new ChaCha20CipherSuite());
        assertEquals(ChaCha20CipherSuite.ID, keyring.currentSuite("penguin").id());
        service.commit("penguin-library", Branch.DEFAULT, v1.id(), retitle("chacha20 edit"), log); // ChaCha20

        // The AES-GCM generation is retained, so the mixed-algorithm history reads: the head under ChaCha20,
        // an older version under AES-GCM.
        assertEquals("chacha20 edit",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));
        assertEquals("aes-gcm edit",
                service.resolve("penguin-library", v1.id()).element(book).getAttribute("title"));
        assertEquals(2, keyring.generations("penguin"));
    }

    @Test
    void aReencryptionPassMigratesAllDataSoTheOldAlgorithmCanBeRetired() {
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("legacy aes-gcm"), log);

        // Migrate to ChaCha20, re-encrypt every version under it, then retire the AES-GCM generation.
        keyring.rotate("penguin", new ChaCha20CipherSuite());
        assertEquals(2, provider.reencode("penguin-library"));
        keyring.retireOldKeys("penguin");

        // Only the ChaCha20 generation remains, yet everything reads — proving the data was migrated, not that
        // AES-GCM is still quietly in use.
        assertEquals(1, keyring.generations("penguin"));
        assertEquals(ChaCha20CipherSuite.ID, keyring.currentSuite("penguin").id());
        assertEquals("legacy aes-gcm",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));

        // New commits keep working under the migrated algorithm.
        var head = service.headOf("penguin-library", Branch.DEFAULT);
        service.commit("penguin-library", Branch.DEFAULT, head, retitle("born on chacha20"), log);
        assertEquals("born on chacha20",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));
    }

    @Test
    void retiringTheOldAlgorithmBeforeReencryptingStrandsOldData() {
        Version v0 = service.share("penguin-library", library(), log); // AES-GCM
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("aes-gcm only"), log);

        // Migrate to ChaCha20 but retire AES-GCM WITHOUT re-encrypting first — the old-algorithm data is now
        // unopenable (the same cautionary rule as key rotation, at the algorithm level).
        keyring.rotate("penguin", new ChaCha20CipherSuite());
        keyring.retireOldKeys("penguin");
        assertThrows(CipherException.class, () -> service.checkout("penguin-library"));
    }

    @Test
    void theTwoSuitesAreGenuinelyDifferentAlgorithms() {
        // Sanity: the two suites don't just relabel one cipher — an AES-GCM blob can't be opened as ChaCha20.
        PayloadCipher aes = new AesGcmCipherSuite().newCipher(new AesGcmCipherSuite().generateKey());
        PayloadCipher chacha = new ChaCha20CipherSuite().newCipher(new ChaCha20CipherSuite().generateKey());
        byte[] plaintext = "a page of the library".getBytes(StandardCharsets.UTF_8);

        assertArrayEquals(plaintext, aes.open(aes.seal(plaintext)));
        assertArrayEquals(plaintext, chacha.open(chacha.seal(plaintext)));
        assertThrows(CipherException.class, () -> chacha.open(aes.seal(plaintext)));
        assertThrows(CipherException.class, () -> aes.open(chacha.seal(plaintext)));
    }

    // ---- helpers ---------------------------------------------------------------

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        project.addElement(b0);
        return project;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }
}
