package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.crypto.KeyRevokedException;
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

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's key-compromise story (spec §14.5): when a tenant's data key is discovered compromised, the
 * operator revokes that generation and emergency-rekeys. Revocation is the <em>fail-closed</em> counterpart
 * to the clean {@code retireOldKeys} path — the keyring refuses to open any blob sealed under a revoked
 * generation, even though its key material may still be present, because a compromised key must not decrypt
 * data one more time. The safe runbook is <b>rotate → re-encrypt → revoke</b>: rotate to a fresh key while
 * the old one can still read, re-seal all data under it ({@code reencode}), then revoke the compromised
 * generation for good.
 *
 * <p>Runs in-process over H2, on the encryption-at-rest datastore setup.
 */
class KeyCompromiseRevocationSyncTest {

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
    void encryptedDatastore() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:gutenberg-revoke-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        keyring = new InMemoryTenantKeyring().withTenant("penguin").withTenant("harper");
        provider = new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(keyring, TENANT_OF));
        service = new RepositoryService(provider);
    }

    @Test
    void theEmergencyRekeyRunbookRotatesReencryptsThenRevokes() {
        // Data written under the (later compromised) generation 1.
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("before compromise"), log);

        // Compromise detected. Runbook: rotate to a fresh key, re-encrypt all data under it while generation 1
        // can still read, then revoke generation 1.
        keyring.rotate("penguin");                    // generation 2 is current and safe
        assertEquals(2, provider.reencode("penguin-library")); // all data re-sealed under generation 2
        keyring.revoke("penguin", 1);

        // Generation 1 is revoked, and everything still reads because no live blob is under it any more.
        assertTrue(keyring.revokedGenerations("penguin").contains(1));
        assertEquals("before compromise",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));

        // New commits keep working under the fresh key.
        var head = service.headOf("penguin-library", Branch.DEFAULT);
        service.commit("penguin-library", Branch.DEFAULT, head, retitle("after rekey"), log);
        assertEquals("after rekey",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));
    }

    @Test
    void aRevokedKeyFailsClosedEvenThoughItsKeyIsStillPresent() {
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("sealed under gen 1"), log);

        // Rotate, then revoke generation 1 WITHOUT re-encrypting the old versions first (the emergency posture:
        // block the compromised key immediately).
        keyring.rotate("penguin");
        keyring.revoke("penguin", 1);

        // The old versions are still sealed under generation 1, and its key is still on the ring (rotation
        // retains it) — yet reads fail closed: a compromised key must not decrypt data again.
        assertEquals(2, keyring.generations("penguin")); // gen-1 key material is still present...
        assertThrows(KeyRevokedException.class, () -> service.checkout("penguin-library")); // ...but refused
        assertThrows(KeyRevokedException.class, () -> service.resolve("penguin-library", v0.id()));
    }

    @Test
    void theActiveKeyCannotBeRevokedWithoutRotatingFirst() {
        service.share("penguin-library", library(), log); // generation 1 is current

        // Revoking the only usable key would leave nothing to seal with — refused, pointing at the runbook.
        assertThrows(IllegalStateException.class, () -> keyring.revoke("penguin", 1));

        // After rotating to a fresh current key, the now-superseded generation 1 can be revoked.
        keyring.rotate("penguin");
        keyring.revoke("penguin", 1);
        assertTrue(keyring.revokedGenerations("penguin").contains(1));
    }

    @Test
    void revocationIsScopedToOneTenantAndGeneration() {
        Version p0 = service.share("penguin-library", library(), log);       // penguin gen 1
        Version h0 = service.share("harper-library", library(), log);        // harper gen 1
        keyring.rotate("penguin");                                           // penguin gen 2
        service.commit("penguin-library", Branch.DEFAULT, p0.id(), retitle("penguin gen-2 data"), log);
        provider.reencode("penguin-library");                               // re-key penguin off gen 1
        keyring.revoke("penguin", 1);                                        // then revoke only penguin's gen 1

        // Penguin reads under its fresh key; Harper — a different tenant — is wholly unaffected by the
        // revocation of Penguin's generation.
        assertEquals("penguin gen-2 data",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));
        assertEquals("Grimms' Fairy Tales",
                service.checkout("harper-library").project().element(book).getAttribute("title"));
        assertEquals(h0.id(), service.headOf("harper-library", Branch.DEFAULT));
        assertTrue(keyring.revokedGenerations("harper").isEmpty());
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
