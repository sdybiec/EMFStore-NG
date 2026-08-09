package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.AesGcmCipherSuite;
import com.humanfactor.emf.repository.crypto.AesGcmPayloadCipher;
import com.humanfactor.emf.repository.crypto.ChaCha20Poly1305PayloadCipher;
import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.HybridPayloadCipher;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.crypto.PayloadCipher;
import com.humanfactor.emf.repository.crypto.PostQuantumCipherSuite;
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

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The tutorial's post-quantum story (spec §14.5): crypto agility lets the Gutenberg library migrate to a
 * quantum-hardened algorithm — a {@link PostQuantumCipherSuite} — with the repository unchanged above the
 * storage seam. The suite seals under a {@link HybridPayloadCipher}: an AES-256-GCM leg cascaded with a
 * ChaCha20-Poly1305 leg under two independently-derived keys, so an adversary must break <em>both</em> to
 * recover plaintext. That is the "harvest now, decrypt later" defence — a future weakness in one primitive
 * (a quantum attack that erodes one family) leaves the other still protecting the data.
 *
 * <p>Runs in-process over H2. Because the suite is just another {@link com.humanfactor.emf.repository.crypto.CipherSuite},
 * the migration reuses the same rotate → re-encrypt → retire machinery as any algorithm change.
 */
class PostQuantumCipherSuiteSyncTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final byte[] MARKER = "Grimms".getBytes(StandardCharsets.UTF_8);

    /** projectId → tenant: the part before the first '-' ("penguin-library" → "penguin"). */
    private static final Function<String, String> TENANT_OF =
            projectId -> projectId.substring(0, projectId.indexOf('-'));

    private JdbcDataSource ds;
    private InMemoryTenantKeyring keyring;
    private JdbcPersistenceProvider provider;
    private RepositoryService service;

    @BeforeEach
    void encryptedDatastoreOnClassicalAes() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:gutenberg-pq-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        keyring = new InMemoryTenantKeyring().withTenant("penguin", new AesGcmCipherSuite());
        provider = new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(keyring, TENANT_OF));
        service = new RepositoryService(provider);
    }

    @Test
    void theLibraryMigratesToThePostQuantumSuite() {
        Version v0 = service.share("penguin-library", library(), log);               // classical AES-GCM
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("pre-quantum"), log);

        // Migrate to the post-quantum hybrid suite, re-encrypt everything under it, retire the classical key.
        keyring.rotate("penguin", new PostQuantumCipherSuite());
        assertEquals(PostQuantumCipherSuite.ID, keyring.currentSuite("penguin").id());
        assertEquals(2, provider.reencode("penguin-library"));
        keyring.retireOldKeys("penguin");
        assertEquals(1, keyring.generations("penguin"));

        // Everything reads under the PQ suite, the bytes at rest are (doubly) ciphertext, and new commits work.
        assertEquals("pre-quantum",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));
        for (byte[] atRest : storedBlobs()) {
            assertFalse(contains(atRest, MARKER), "plaintext leaked into the datastore");
        }
        var head = service.headOf("penguin-library", Branch.DEFAULT);
        service.commit("penguin-library", Branch.DEFAULT, head, retitle("quantum-safe"), log);
        assertEquals("quantum-safe",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));
    }

    @Test
    void breakingEitherLayerAloneDoesNotRevealThePlaintext() throws Exception {
        // Build the hybrid from two legs whose keys we hold, to peel it apart.
        AesGcmPayloadCipher innerLeg = new AesGcmPayloadCipher(aes());
        ChaCha20Poly1305PayloadCipher outerLeg = new ChaCha20Poly1305PayloadCipher(chacha());
        HybridPayloadCipher hybrid = new HybridPayloadCipher(innerLeg, outerLeg);

        byte[] plaintext = "Grimms' Fairy Tales, confidential edition".getBytes(StandardCharsets.UTF_8);
        byte[] sealed = hybrid.seal(plaintext);

        // With both legs, it round-trips.
        assertArrayEquals(plaintext, hybrid.open(sealed));

        // An adversary who breaks only the OUTER (ChaCha20) leg recovers the inner AES-GCM ciphertext, not the
        // plaintext — still opaque, still needing the second primitive broken.
        byte[] afterOuter = outerLeg.open(sealed);
        assertFalse(contains(afterOuter, "Grimms".getBytes(StandardCharsets.UTF_8)),
                "peeling one layer must not reveal plaintext");
        assertArrayEquals(plaintext, innerLeg.open(afterOuter)); // only the second break finishes the job
    }

    @Test
    void keyDerivationIsDeterministicSoRebuiltCiphersInteroperate() {
        // The keyring rebuilds the cipher on every access — a cipher rebuilt from the same stored key must
        // open what an earlier instance sealed (deterministic HKDF leg-key derivation).
        PostQuantumCipherSuite suite = new PostQuantumCipherSuite();
        SecretKey master = suite.generateKey();
        byte[] plaintext = "a page of the library".getBytes(StandardCharsets.UTF_8);

        byte[] sealed = suite.newCipher(master).seal(plaintext);
        assertArrayEquals(plaintext, suite.newCipher(master).open(sealed)); // different instance, same key

        // A different master key cannot open it, and a tampered blob is rejected (both legs authenticate).
        assertThrows(CipherException.class, () -> suite.newCipher(suite.generateKey()).open(sealed));
        byte[] tampered = sealed.clone();
        tampered[tampered.length - 1] ^= 0x01;
        assertThrows(CipherException.class, () -> suite.newCipher(master).open(tampered));
    }

    @Test
    void thePostQuantumSuiteIsDistinctFromTheClassicalOnes() {
        PostQuantumCipherSuite pq = new PostQuantumCipherSuite();
        SecretKey master = pq.generateKey();
        byte[] plaintext = "cross-suite check".getBytes(StandardCharsets.UTF_8);
        byte[] pqSealed = pq.newCipher(master).seal(plaintext);

        // A classical AES-GCM cipher cannot open a hybrid PQ blob (the outer ChaCha20 layer is in the way).
        assertThrows(CipherException.class, () -> new AesGcmPayloadCipher(master).open(pqSealed));
    }

    // ---- helpers ---------------------------------------------------------------

    private static SecretKey aes() throws Exception {
        KeyGenerator g = KeyGenerator.getInstance("AES");
        g.init(256);
        return g.generateKey();
    }

    private static SecretKey chacha() throws Exception {
        KeyGenerator g = KeyGenerator.getInstance("ChaCha20");
        g.init(256);
        return g.generateKey();
    }

    private List<byte[]> storedBlobs() {
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT data FROM versions")) {
            List<byte[]> blobs = new ArrayList<>();
            while (rs.next()) {
                blobs.add(rs.getBytes(1));
            }
            return blobs;
        } catch (Exception e) {
            throw new IllegalStateException("read raw blobs", e);
        }
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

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
