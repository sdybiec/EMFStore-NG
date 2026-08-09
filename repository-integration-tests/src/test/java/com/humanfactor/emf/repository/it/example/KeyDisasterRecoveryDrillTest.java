package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.EscrowDepositor;
import com.humanfactor.emf.repository.crypto.EscrowRecoveryAgent;
import com.humanfactor.emf.repository.crypto.InMemoryEscrowVault;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.codec.IntegrityVerifier;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.StoreBackup;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.api.backup.IntegrityReport;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The full disaster-recovery drill (production-readiness PROD-05): restore a tenant's <b>data and its
 * keys</b> together, from nothing. This is the acceptance criterion the escrow test alone does not cover —
 * it recovers keys against a still-live store; here the store <i>itself</i> is lost and rebuilt from a
 * {@link StoreBackup} archive, and only the combination of the restored archive <i>and</i> the escrow-
 * recovered keyring makes the encrypted history readable again.
 *
 * <p>The archive is written through the same {@link EncryptingVersionCodec} the store uses, so it holds
 * ciphertext at rest. That is the whole point: a backup you could read without the keys would be a leak, and
 * a backup you cannot read without the keys proves the crypto-shred deletion property (destroy the keys and
 * even the backups are inert).
 */
class KeyDisasterRecoveryDrillTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    /** projectId → tenant: the part before the first '-' ("acme-lib" → "acme"). */
    private static final Function<String, String> TENANT_OF =
            projectId -> projectId.substring(0, projectId.indexOf('-'));

    private KeyPair escrowKeyPair;
    private EscrowDepositor depositor;
    private InMemoryEscrowVault vault;
    private InMemoryTenantKeyring keyring;

    @BeforeEach
    void escrowArmedKeyring() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        escrowKeyPair = generator.generateKeyPair();
        depositor = new EscrowDepositor(escrowKeyPair.getPublic());
        vault = new InMemoryEscrowVault();
        keyring = new InMemoryTenantKeyring().withEscrow(depositor, vault).withTenant("acme");
    }

    private JdbcDataSource freshDataSource() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:dr-drill-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }

    private InMemoryProject library() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void restoresBothDataAndKeysFromNothing() {
        // --- Live, encrypted-at-rest store with escrowed keys --------------------------------------------
        JdbcPersistenceProvider source = new JdbcPersistenceProvider(freshDataSource())
                .withCodec(new EncryptingVersionCodec(keyring, TENANT_OF));
        RepositoryService svc = new RepositoryService(source);
        Version v0 = svc.share("acme-lib", library(), log);
        svc.commit("acme-lib", Branch.DEFAULT, v0.id(), retitle("annotated"), log);

        // --- Back up: the archive is ciphertext (sealed with the same encrypting codec) ------------------
        StoreBackup backupWithKeys = new StoreBackup(new EncryptingVersionCodec(keyring, TENANT_OF));
        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        backupWithKeys.backup(source, archive);
        byte[] bytes = archive.toByteArray();

        // --- Disaster: the store is gone AND the operational keyring is lost -----------------------------
        // Restoring with an empty keyring fails at decode — the archive is inert without the tenant keys.
        StoreBackup backupNoKeys = new StoreBackup(new EncryptingVersionCodec(new InMemoryTenantKeyring(), TENANT_OF));
        assertThrows(CipherException.class,
                () -> backupNoKeys.restore(new ByteArrayInputStream(bytes), new InMemoryPersistenceProvider()));

        // ...and non-destructive verification reports the loss as a problem rather than throwing.
        IntegrityReport withoutKeys = backupNoKeys.verify(new ByteArrayInputStream(bytes));
        assertFalse(withoutKeys.ok());
        assertTrue(withoutKeys.problems().stream().anyMatch(p -> p.detail().contains("missing tenant key")));

        // --- Recovery: rebuild the keyring from escrow, THEN restore the archive -------------------------
        InMemoryTenantKeyring recovered = new EscrowRecoveryAgent(escrowKeyPair.getPrivate()).recover(vault, "acme");
        StoreBackup backupRecovered = new StoreBackup(new EncryptingVersionCodec(recovered, TENANT_OF));

        // The recovered archive verifies clean...
        assertTrue(backupRecovered.verify(new ByteArrayInputStream(bytes)).ok());

        // ...and restores into a brand-new store that reads the encrypted history again.
        JdbcPersistenceProvider restored = new JdbcPersistenceProvider(freshDataSource())
                .withCodec(new EncryptingVersionCodec(recovered, TENANT_OF));
        backupRecovered.restore(new ByteArrayInputStream(bytes), restored);

        RepositoryService restoredSvc = new RepositoryService(restored);
        assertEquals("annotated",
                restoredSvc.checkout("acme-lib", Branch.DEFAULT).project().element(book).getAttribute("title"));
        assertEquals(2, restoredSvc.getHistory("acme-lib", Branch.DEFAULT).size());

        // The restored store is structurally sound.
        assertTrue(new IntegrityVerifier(restored).verify().ok());
    }
}
