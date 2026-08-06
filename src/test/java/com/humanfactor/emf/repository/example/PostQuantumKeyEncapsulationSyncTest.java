package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.DhKemKeyEncapsulation;
import com.humanfactor.emf.repository.crypto.Encapsulation;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.crypto.PostQuantumKeyEncapsulation;
import com.humanfactor.emf.repository.crypto.PostQuantumKeyEncapsulation.HybridKeyPair;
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
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's post-quantum key-encapsulation story (spec §14.5): the KEM counterpart to the hybrid
 * cipher suite. Where that hardened the payload (the symmetric/DEM layer), a {@link PostQuantumKeyEncapsulation}
 * hardens the protection of the <em>data key</em> itself — the asymmetric layer a quantum computer actually
 * attacks (Shor breaks RSA/ECDH key transport). It runs two independent KEMs — X25519 as the classical leg,
 * X448 standing in for a lattice KEM (ML-KEM) on a JDK without one — and combines their shared secrets, so an
 * adversary who records the wrapped key today and later breaks one leg still cannot recover it: the
 * harvest-now-decrypt-later defence, applied to key transport/escrow.
 *
 * <p>Runs in-process over H2 for the end-to-end case: a data key wrapped under the hybrid KEM is delivered,
 * unwrapped, and shown to decrypt the encrypted-at-rest library.
 */
class PostQuantumKeyEncapsulationSyncTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", java.time.Instant.ofEpochSecond(1_700), "edit");

    private static final Function<String, String> TENANT_OF =
            projectId -> projectId.substring(0, projectId.indexOf('-'));

    private PostQuantumKeyEncapsulation kem;

    @BeforeEach
    void hybridKem() {
        kem = new PostQuantumKeyEncapsulation();
    }

    @Test
    void theKemDeliversADataKeyThatDecryptsTheLibraryAtRest() throws Exception {
        HybridKeyPair recipient = kem.generateKeyPair(); // the storage node's two-leg key pair
        SecretKey dataKey = aesDataKey();

        // An operator wraps the tenant's data key under the recipient's PUBLIC key (needs no private key), and
        // the wrapped envelope reveals nothing of the raw key.
        byte[] envelope = kem.wrapKey(recipient.publicKey(), dataKey);
        assertFalse(contains(envelope, dataKey.getEncoded()), "raw data key must not appear in the envelope");

        // The library is sealed at rest under the original data key.
        JdbcDataSource ds = h2();
        seal(ds, dataKey);

        // The recipient decapsulates with BOTH private keys, recovers the exact data key, and reads the library.
        SecretKey recovered = kem.unwrapKey(recipient, envelope);
        RepositoryService reader = new RepositoryService(new JdbcPersistenceProvider(ds)
                .withCodec(new EncryptingVersionCodec(
                        new InMemoryTenantKeyring().withTenant("penguin", recovered), TENANT_OF)));
        assertEquals("kem-delivered", reader.checkout("penguin-library").project().element(book).getAttribute("title"));
    }

    @Test
    void breakingOnlyOneKemLegCannotRecoverTheKey() {
        HybridKeyPair recipient = kem.generateKeyPair();
        HybridKeyPair other = kem.generateKeyPair();
        byte[] envelope = kem.wrapKey(recipient.publicKey(), aesDataKey());

        // An attacker who has broken (only) the classical leg holds its private key but not the PQ leg's — the
        // combined secret still can't be formed, so the recorded envelope stays sealed.
        HybridKeyPair classicalOnly = new HybridKeyPair(recipient.classical(), other.pq());
        assertThrows(CipherException.class, () -> kem.unwrapKey(classicalOnly, envelope));

        // Symmetrically, the PQ leg alone is not enough either — both legs are required.
        HybridKeyPair pqOnly = new HybridKeyPair(other.classical(), recipient.pq());
        assertThrows(CipherException.class, () -> kem.unwrapKey(pqOnly, envelope));

        // With both correct legs it opens.
        SecretKey dataKey = aesDataKey();
        assertArrayEquals(dataKey.getEncoded(),
                kem.unwrapKey(recipient, kem.wrapKey(recipient.publicKey(), dataKey)).getEncoded());
    }

    @Test
    void theKemIsCorrectFreshAndTamperEvident() {
        HybridKeyPair recipient = kem.generateKeyPair();

        // Each encapsulation draws fresh ephemeral keys, so ciphertexts differ, yet each decapsulates to its
        // own shared secret.
        Encapsulation e1 = kem.encapsulate(recipient.publicKey());
        Encapsulation e2 = kem.encapsulate(recipient.publicKey());
        assertFalse(Arrays.equals(e1.ciphertext(), e2.ciphertext()), "ciphertext should be fresh per encapsulation");
        assertArrayEquals(e1.sharedSecret().getEncoded(), kem.decapsulate(recipient, e1.ciphertext()).getEncoded());
        assertArrayEquals(e2.sharedSecret().getEncoded(), kem.decapsulate(recipient, e2.ciphertext()).getEncoded());

        // A tampered envelope and an unrelated recipient are both rejected.
        byte[] envelope = kem.wrapKey(recipient.publicKey(), aesDataKey());
        byte[] tampered = envelope.clone();
        tampered[tampered.length - 1] ^= 0x01;
        assertThrows(CipherException.class, () -> kem.unwrapKey(recipient, tampered));
        assertThrows(CipherException.class, () -> kem.unwrapKey(kem.generateKeyPair(), envelope));
    }

    @Test
    void theSecondLegIsPluggableBehindTheSeam() {
        // The default hybrid names both legs; the classical leg is X25519, the PQ slot X448.
        assertTrue(kem.id().contains("X25519") && kem.id().contains("X448"), kem.id());

        // The PQ leg is just a KeyEncapsulation — a real ML-KEM drops in here. Swapping the second leg (shown
        // with another DH KEM) still round-trips, proving the seam, not the specific primitive.
        PostQuantumKeyEncapsulation swapped = new PostQuantumKeyEncapsulation(
                new DhKemKeyEncapsulation("X25519"), new DhKemKeyEncapsulation("X25519"));
        HybridKeyPair recipient = swapped.generateKeyPair();
        SecretKey dataKey = aesDataKey();
        assertArrayEquals(dataKey.getEncoded(),
                swapped.unwrapKey(recipient, swapped.wrapKey(recipient.publicKey(), dataKey)).getEncoded());
    }

    // ---- helpers ---------------------------------------------------------------

    private static SecretKey aesDataKey() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(256);
            return generator.generateKey();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JdbcDataSource h2() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:gutenberg-kem-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private void seal(JdbcDataSource ds, SecretKey dataKey) {
        RepositoryService service = new RepositoryService(new JdbcPersistenceProvider(ds)
                .withCodec(new EncryptingVersionCodec(
                        new InMemoryTenantKeyring().withTenant("penguin", dataKey), TENANT_OF)));
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("kem-delivered"), log);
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
