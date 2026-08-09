package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.crypto.PayloadCipher;
import com.humanfactor.emf.repository.crypto.TenantKeyring;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.api.CheckoutResult;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's encryption-at-rest story (spec §14.5): the Gutenberg libraries of two publisher tenants —
 * <b>Penguin</b> and <b>Harper</b> — live in one shared JDBC datastore, but each tenant's bytes are sealed
 * under its <em>own</em> data key. Encryption slots in at the storage seam as an {@link EncryptingVersionCodec}
 * over the {@link JdbcPersistenceProvider}, so the versioning engine above it never knows: the running server
 * round-trips plaintext exactly as always, while the {@code data} column holds ciphertext. Because the key is
 * per tenant (a {@link TenantKeyring} stands in for a KMS), one tenant's stored history cannot be opened with
 * another tenant's key — a stolen database is inert without the matching keys.
 *
 * <p>The demonstration inspects the raw bytes on disk (a direct {@code SELECT} of the blob) to prove they are
 * opaque, contrasts them with an unencrypted control provider, and shows authenticated AES-GCM rejecting both
 * the wrong key and a tampered blob.
 */
class PerTenantEncryptionAtRestSyncTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final byte[] TITLE_MARKER = "Grimms".getBytes(StandardCharsets.UTF_8);

    /** projectId → tenant: the part before the first '-' ("penguin-library" → "penguin"). */
    private static final Function<String, String> TENANT_OF =
            projectId -> projectId.substring(0, projectId.indexOf('-'));

    private JdbcDataSource ds;
    private TenantKeyring keyring;

    @BeforeEach
    void sharedDatastoreWithPerTenantKeys() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:gutenberg-crypto-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        keyring = new InMemoryTenantKeyring().withTenant("penguin").withTenant("harper");
    }

    @Test
    void whatIsWrittenToTheDatastoreIsCiphertextNotPlaintext() {
        RepositoryService service = new RepositoryService(
                new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(keyring, TENANT_OF)));
        service.share("penguin-library", library(), log); // title "Grimms' Fairy Tales" is now at rest

        // The plaintext title never appears in the stored bytes — the blob is opaque at rest.
        for (byte[] atRest : storedBlobs(ds)) {
            assertFalse(contains(atRest, TITLE_MARKER), "plaintext title leaked into the datastore");
        }

        // Control: the same share through an unencrypted provider *does* leave the title in the clear,
        // so the assertion above is proving real encryption, not an empty datastore.
        JdbcDataSource plain = new JdbcDataSource();
        plain.setURL("jdbc:h2:mem:gutenberg-plain-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        new RepositoryService(new JdbcPersistenceProvider(plain)).share("penguin-library", library(), log);
        assertTrue(storedBlobs(plain).stream().anyMatch(b -> contains(b, TITLE_MARKER)),
                "control provider should store the title in the clear");
    }

    @Test
    void theRunningServerRoundTripsPlaintextTransparently() {
        RepositoryService service = new RepositoryService(
                new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(keyring, TENANT_OF)));

        // Above the storage seam, encryption is invisible: share, commit and checkout behave exactly as normal.
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("Grimms' Fairy Tales (annotated)"), log);

        CheckoutResult out = service.checkout("penguin-library");
        assertEquals("Grimms' Fairy Tales (annotated)", out.project().element(book).getAttribute("title"));
        assertEquals(2, service.getHistory("penguin-library", Branch.DEFAULT).size()); // v0 + one commit

        // Harper's separately-keyed library lives in the same datastore and round-trips just as cleanly.
        Version h0 = service.share("harper-library", library(), log);
        assertEquals("Grimms' Fairy Tales", service.checkout("harper-library").project().element(book).getAttribute("title"));
        assertEquals(h0.id(), service.headOf("harper-library", Branch.DEFAULT));
    }

    @Test
    void oneTenantsDataCannotBeOpenedWithAnotherTenantsKey() {
        // Penguin's library is written under Penguin's key.
        new RepositoryService(new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(keyring, TENANT_OF)))
                .share("penguin-library", library(), log);

        // An attacker with the raw database and Penguin's blobs, but who reaches for the WRONG tenant's key
        // (mis-mapping penguin-library → harper), cannot open a single version — GCM's tag rejects it.
        Function<String, String> misMap = projectId -> "harper";
        RepositoryService withWrongKey = new RepositoryService(
                new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(keyring, misMap)));
        assertThrows(CipherException.class, () -> withWrongKey.checkout("penguin-library"));

        // And a keyring that simply doesn't hold Penguin's key can't fabricate one — no key, no plaintext.
        TenantKeyring harperOnly = new InMemoryTenantKeyring().withTenant("harper");
        RepositoryService withoutKey = new RepositoryService(
                new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(harperOnly, TENANT_OF)));
        assertThrows(CipherException.class, () -> withoutKey.checkout("penguin-library"));
    }

    @Test
    void authenticatedEncryptionRejectsWrongKeyAndTampering() {
        PayloadCipher penguin = keyring.cipherFor("penguin");
        PayloadCipher harper = keyring.cipherFor("harper");
        byte[] plaintext = "a book's confidential draft".getBytes(StandardCharsets.UTF_8);

        byte[] sealed = penguin.seal(plaintext);
        assertArrayEquals(plaintext, penguin.open(sealed)); // the right key round-trips

        // The wrong tenant's key cannot open it (authenticated decryption fails, not silently mis-decrypts).
        assertThrows(CipherException.class, () -> harper.open(sealed));

        // A single flipped byte anywhere in the blob is caught by the authentication tag.
        byte[] tampered = sealed.clone();
        tampered[tampered.length - 1] ^= 0x01;
        assertThrows(CipherException.class, () -> penguin.open(tampered));
    }

    // ---- helpers ---------------------------------------------------------------

    private List<byte[]> storedBlobs(JdbcDataSource dataSource) {
        try (Connection c = dataSource.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT data FROM versions")) {
            List<byte[]> blobs = new java.util.ArrayList<>();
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
