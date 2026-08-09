package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.HsmTenantKeyring;
import com.humanfactor.emf.repository.crypto.SoftHsmDevice;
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
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's HSM story (spec §14.5): the per-tenant data keys that encrypt the Gutenberg library at
 * rest never leave a hardware-security-module boundary. An {@link HsmTenantKeyring} over a
 * {@link SoftHsmDevice} holds each tenant's key <em>inside</em> the device, addressable only by an opaque
 * handle; the seal/open runs in the device, so plaintext key material never reaches the JVM heap. It plugs
 * into the same {@link EncryptingVersionCodec} seam as any other keyring, so the repository encrypts at
 * rest with HSM-held keys unchanged above the storage boundary.
 *
 * <p>Because the only copy of a key lives in the device, shredding it there ({@link SoftHsmDevice#destroyKey})
 * makes the data unrecoverable — the behavioural proof that the application never held the key.
 */
class HsmEncryptionSyncTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final byte[] TITLE_MARKER = "Grimms".getBytes(StandardCharsets.UTF_8);

    /** projectId → tenant: the part before the first '-' ("penguin-library" → "penguin"). */
    private static final Function<String, String> TENANT_OF =
            projectId -> projectId.substring(0, projectId.indexOf('-'));

    private JdbcDataSource ds;
    private SoftHsmDevice hsm;
    private HsmTenantKeyring keyring;

    @BeforeEach
    void encryptedDatastoreBackedByAnHsm() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:gutenberg-hsm-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        hsm = new SoftHsmDevice();
        keyring = new HsmTenantKeyring(hsm).withTenant("penguin").withTenant("harper");
    }

    private RepositoryService serviceOver(HsmTenantKeyring ring) {
        return new RepositoryService(
                new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(ring, TENANT_OF)));
    }

    @Test
    void theLibraryEncryptsAtRestWithKeysHeldInTheHsm() {
        RepositoryService service = serviceOver(keyring);
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("annotated"), log);

        // Above the storage seam the HSM is invisible: the server round-trips plaintext exactly as normal.
        assertEquals("annotated", service.checkout("penguin-library").project().element(book).getAttribute("title"));

        // What is written to the datastore is ciphertext — the plaintext title never appears at rest.
        for (byte[] atRest : storedBlobs()) {
            assertFalse(contains(atRest, TITLE_MARKER), "plaintext title leaked into the datastore");
        }

        // Application code holds only an opaque handle for the tenant's key — the key itself stays in the HSM.
        String handle = keyring.handleFor("penguin");
        assertNotNull(handle);
        assertTrue(hsm.containsKey(handle));
    }

    @Test
    void whenTheHsmShredsTheKeyTheDataIsUnrecoverable() {
        RepositoryService service = serviceOver(keyring);
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("classified"), log);

        // Shred the key inside the device (decommission). The application never held a copy, so there is no
        // fallback — the encrypted-at-rest data is now permanently unreadable.
        hsm.destroyKey(keyring.handleFor("penguin"));
        assertThrows(CipherException.class, () -> service.checkout("penguin-library"));
    }

    @Test
    void dataSealedInOneDeviceCannotBeReadByAnother() {
        serviceOver(keyring).share("penguin-library", library(), log);

        // A different HSM — a stolen database wired to an attacker's device — has no key for this handle, so
        // it cannot open a single version.
        HsmTenantKeyring otherDevice = new HsmTenantKeyring(new SoftHsmDevice()).withTenant("penguin");
        assertThrows(CipherException.class, () -> serviceOver(otherDevice).checkout("penguin-library"));
    }

    @Test
    void eachTenantHasItsOwnHsmKey() {
        RepositoryService service = serviceOver(keyring);
        Version p0 = service.share("penguin-library", library(), log);
        Version h0 = service.share("harper-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, p0.id(), retitle("penguin data"), log);
        service.commit("harper-library", Branch.DEFAULT, h0.id(), retitle("harper data"), log);

        // Distinct handles, distinct in-device keys.
        assertFalse(keyring.handleFor("penguin").equals(keyring.handleFor("harper")));

        // Each tenant reads its own data; sealing under one tenant's HSM key can't be opened with another's.
        assertEquals("penguin data", service.checkout("penguin-library").project().element(book).getAttribute("title"));
        assertEquals("harper data", service.checkout("harper-library").project().element(book).getAttribute("title"));
        byte[] penguinBlob = storedBlobsFor("penguin-library").get(0);
        assertThrows(CipherException.class, () -> hsm.decrypt(keyring.handleFor("harper"), penguinBlob));
    }

    // ---- helpers ---------------------------------------------------------------

    private List<byte[]> storedBlobs() {
        return query("SELECT data FROM versions");
    }

    private List<byte[]> storedBlobsFor(String projectId) {
        return query("SELECT data FROM versions WHERE project = '" + projectId + "'");
    }

    private List<byte[]> query(String sql) {
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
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
