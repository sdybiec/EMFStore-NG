package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.tenant.TenantLifecycle;
import com.humanfactor.emf.repository.admin.tenant.TenantNotWritableException;
import com.humanfactor.emf.repository.admin.tenant.TenantStatus;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link TenantLifecycle} (production-readiness PROD-10): provision/suspend/resume, the write guard,
 * legal hold + confirmation guardrails, and — the heart of it — that delete crypto-shreds a tenant so its
 * encrypted-at-rest history is permanently unreadable AND its escrow recovery path is gone.
 */
class TenantLifecycleTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");
    private static final Function<String, String> TENANT_OF =
            projectId -> projectId.substring(0, projectId.indexOf('-'));

    private KeyPair escrowKeys;
    private InMemoryEscrowVault vault;
    private InMemoryTenantKeyring keyring;
    private InMemoryAuditLog audit;
    private TenantLifecycle lifecycle;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        escrowKeys = gen.generateKeyPair();
        vault = new InMemoryEscrowVault();
        keyring = new InMemoryTenantKeyring().withEscrow(new EscrowDepositor(escrowKeys.getPublic()), vault);
        audit = new InMemoryAuditLog();
        lifecycle = new TenantLifecycle(keyring, vault, audit);
    }

    private InMemoryProject library() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void provisionSuspendResumeGovernWritability() {
        lifecycle.provision("acme", keyring::withTenant); // seed: create the tenant key
        assertEquals(TenantStatus.ACTIVE, lifecycle.status("acme"));
        lifecycle.requireWritable("acme"); // no throw

        lifecycle.suspend("acme");
        assertEquals(TenantStatus.SUSPENDED, lifecycle.status("acme"));
        assertThrows(TenantNotWritableException.class, () -> lifecycle.requireWritable("acme"));

        lifecycle.resume("acme");
        lifecycle.requireWritable("acme"); // writable again; data was kept throughout
    }

    @Test
    void deleteCryptoShredsSoTheEncryptedHistoryAndEscrowAreBothGone() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:shred-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        lifecycle.provision("acme", keyring::withTenant);

        // Write encrypted-at-rest history for the tenant.
        RepositoryService svc = new RepositoryService(
                new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(keyring, TENANT_OF)));
        Version v0 = svc.share("acme-lib", library(), log);
        svc.commit("acme-lib", Branch.DEFAULT, v0.id(),
                new ChangePackage(List.of(new AttributeOperation(book, "title", null, "secret")), log), log);
        // Sanity: readable while the tenant lives.
        assertEquals("secret", svc.checkout("acme-lib").project().element(book).getAttribute("title"));

        // Escrow currently holds a recovery copy.
        assertFalse(vault.deposited("acme").isEmpty());

        // Crypto-shred delete.
        lifecycle.delete("acme", "acme");
        assertEquals(TenantStatus.DELETED, lifecycle.status("acme"));

        // The encrypted history is now inert — a server on the (shredded) keyring cannot read it.
        RepositoryService afterShred = new RepositoryService(
                new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(keyring, TENANT_OF)));
        assertThrows(CipherException.class, () -> afterShred.checkout("acme-lib"));

        // ...and the escrow recovery path is gone too — recovery has nothing to rebuild from, so it fails.
        assertTrue(vault.deposited("acme").isEmpty());
        EscrowRecoveryAgent custodian = new EscrowRecoveryAgent(escrowKeys.getPrivate());
        assertThrows(CipherException.class, () -> custodian.recover(vault, "acme"));

        // The irreversible action is audited.
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("tenant-delete")));
    }

    @Test
    void deleteRequiresConfirmationMatchingTheTenantId() {
        lifecycle.provision("acme", keyring::withTenant);
        assertThrows(IllegalArgumentException.class, () -> lifecycle.delete("acme", "wrong"));
        assertEquals(TenantStatus.ACTIVE, lifecycle.status("acme")); // not deleted
    }

    @Test
    void legalHoldRefusesDeletionUntilReleased() {
        lifecycle.provision("acme", keyring::withTenant);
        lifecycle.placeLegalHold("acme");
        assertThrows(IllegalStateException.class, () -> lifecycle.delete("acme", "acme"));

        lifecycle.releaseLegalHold("acme");
        lifecycle.delete("acme", "acme"); // now allowed
        assertEquals(TenantStatus.DELETED, lifecycle.status("acme"));
    }

    @Test
    void deleteIsIdempotent() {
        lifecycle.provision("acme", keyring::withTenant);
        lifecycle.delete("acme", "acme");
        lifecycle.delete("acme", "acme"); // no throw, still deleted
        assertEquals(TenantStatus.DELETED, lifecycle.status("acme"));
    }
}
