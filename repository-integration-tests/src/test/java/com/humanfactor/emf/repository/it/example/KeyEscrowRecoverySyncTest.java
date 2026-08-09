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
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.h2.jdbcx.JdbcDataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The tutorial's key-escrow and recovery story (spec §14.5): losing the operational keyring must not mean
 * losing the encrypted-at-rest library. As each tenant data key is minted, an {@link InMemoryTenantKeyring}
 * armed {@link InMemoryTenantKeyring#withEscrow with escrow} wraps it under the escrow <em>public</em> key
 * (an {@link EscrowDepositor}) and parks it in an {@link InMemoryEscrowVault} — the vault holds only
 * ciphertext, so it can live in lower-trust storage. When the keyring is gone, the custodian who holds the
 * escrow <em>private</em> key (an {@link EscrowRecoveryAgent}) unwraps the deposited keys and rebuilds the
 * keyring — every generation restored — so the history reads again. Only that custodian can: the deposit
 * side and any wrong key are powerless.
 *
 * <p>Runs in-process over H2, on the encryption-at-rest datastore setup.
 */
class KeyEscrowRecoverySyncTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    /** projectId → tenant: the part before the first '-' ("penguin-library" → "penguin"). */
    private static final Function<String, String> TENANT_OF =
            projectId -> projectId.substring(0, projectId.indexOf('-'));

    private JdbcDataSource ds;
    private KeyPair escrowKeyPair;
    private EscrowDepositor depositor;
    private InMemoryEscrowVault vault;
    private InMemoryTenantKeyring keyring;

    @BeforeEach
    void encryptedDatastoreWithEscrow() throws Exception {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:gutenberg-escrow-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        escrowKeyPair = generator.generateKeyPair();
        depositor = new EscrowDepositor(escrowKeyPair.getPublic());
        vault = new InMemoryEscrowVault();

        // The operational keyring escrows every data key it mints, under the escrow public key.
        keyring = new InMemoryTenantKeyring()
                .withEscrow(depositor, vault)
                .withTenant("penguin").withTenant("harper");
    }

    private RepositoryService serviceOver(InMemoryTenantKeyring ring) {
        return new RepositoryService(
                new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(ring, TENANT_OF)));
    }

    @Test
    void aLostKeyringIsRebuiltFromEscrowAndTheDataReadsAgain() {
        RepositoryService service = serviceOver(keyring);
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("annotated"), log);

        // Disaster: the operational keyring is lost. A server on a fresh, empty keyring can't read anything —
        // the ciphertext at rest is inert without the keys.
        RepositoryService afterLoss = serviceOver(new InMemoryTenantKeyring());
        assertThrows(CipherException.class, () -> afterLoss.checkout("penguin-library"));

        // Recovery: the custodian with the escrow private key rebuilds the keyring from the vault, and a
        // server on the recovered keyring reads the encrypted-at-rest history again.
        EscrowRecoveryAgent custodian = new EscrowRecoveryAgent(escrowKeyPair.getPrivate());
        InMemoryTenantKeyring recovered = custodian.recover(vault, "penguin");
        RepositoryService restored = serviceOver(recovered);
        assertEquals("annotated", restored.checkout("penguin-library").project().element(book).getAttribute("title"));
        assertEquals(2, restored.getHistory("penguin-library", Branch.DEFAULT).size());
    }

    @Test
    void recoveryRestoresEveryRotatedGeneration() {
        RepositoryService service = serviceOver(keyring);
        Version v0 = service.share("penguin-library", library(), log);       // generation 1
        Version v1 = service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("gen-1 edit"), log);
        keyring.rotate("penguin");                                           // generation 2 (also escrowed)
        service.commit("penguin-library", Branch.DEFAULT, v1.id(), retitle("gen-2 edit"), log);

        // Both generations were escrowed as they were minted.
        assertEquals(2, vault.deposited("penguin").size());

        // Recover from escrow: the rebuilt keyring carries both generations, so the whole mixed-key history
        // reads — old versions under generation 1, the newest under generation 2.
        InMemoryTenantKeyring recovered =
                new EscrowRecoveryAgent(escrowKeyPair.getPrivate()).recover(vault, "penguin");
        assertEquals(2, recovered.generations("penguin"));
        RepositoryService restored = serviceOver(recovered);
        assertEquals("gen-2 edit", restored.checkout("penguin-library").project().element(book).getAttribute("title"));
        assertEquals("gen-1 edit", restored.resolve("penguin-library", v1.id()).element(book).getAttribute("title"));
    }

    @Test
    void onlyTheCustodianWithThePrivateKeyCanRecover() throws Exception {
        RepositoryService service = serviceOver(keyring);
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("secret draft"), log);

        // A different key pair's custodian cannot unwrap the escrowed keys — recovery is gated on the one
        // private key, so a stolen vault is as inert as the stolen database.
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        EscrowRecoveryAgent impostor = new EscrowRecoveryAgent(generator.generateKeyPair().getPrivate());
        assertThrows(CipherException.class, () -> impostor.recover(vault, "penguin"));

        // The genuine custodian recovers and reads the data.
        InMemoryTenantKeyring recovered =
                new EscrowRecoveryAgent(escrowKeyPair.getPrivate()).recover(vault, "penguin");
        assertEquals("secret draft",
                serviceOver(recovered).checkout("penguin-library").project().element(book).getAttribute("title"));
    }

    @Test
    void recoveryIsScopedToTheRecoveredTenant() {
        RepositoryService service = serviceOver(keyring);
        Version p0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, p0.id(), retitle("penguin data"), log);
        service.share("harper-library", library(), log);

        // Recovering only Penguin rebuilds a keyring that reads Penguin's library but not Harper's — the
        // custodian restores exactly the tenant asked for, nothing more.
        InMemoryTenantKeyring penguinOnly =
                new EscrowRecoveryAgent(escrowKeyPair.getPrivate()).recover(vault, "penguin");
        RepositoryService restored = serviceOver(penguinOnly);
        assertEquals("penguin data", restored.checkout("penguin-library").project().element(book).getAttribute("title"));
        assertThrows(CipherException.class, () -> restored.checkout("harper-library"));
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
