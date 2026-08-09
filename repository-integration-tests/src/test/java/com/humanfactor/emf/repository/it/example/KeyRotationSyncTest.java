package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.CipherException;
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

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The tutorial's key-rotation story (spec §14.5): the per-tenant data key protecting the Gutenberg library
 * at rest is rotated without downtime and without re-writing history up front. An {@link InMemoryTenantKeyring}
 * carries a tenant's key as a series of <em>generations</em> — {@link InMemoryTenantKeyring#rotate rotate}
 * advances the current one so new writes seal under the new key, while the previous generations stay on the
 * ring to open data written before the rotation. When the operator is ready to retire the old key, a
 * re-encryption pass ({@link JdbcPersistenceProvider#reencode}) re-seals every stored version under the
 * current key, after which {@link InMemoryTenantKeyring#retireOldKeys retireOldKeys} drops the superseded
 * generation for good.
 *
 * <p>Runs in-process over H2, on the same shared-datastore setup as the encryption-at-rest demonstration.
 */
class KeyRotationSyncTest {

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
        ds.setURL("jdbc:h2:mem:gutenberg-rotate-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        keyring = new InMemoryTenantKeyring().withTenant("penguin").withTenant("harper");
        provider = new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(keyring, TENANT_OF));
        service = new RepositoryService(provider);
    }

    @Test
    void afterRotationOldDataStillReadsAndNewWritesUseTheNewKey() {
        // Data written under generation 1.
        Version v0 = service.share("penguin-library", library(), log);
        Version v1 = service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("gen-1 edit"), log);

        // Rotate Penguin's key: generation 2 becomes current, generation 1 stays on the ring.
        keyring.rotate("penguin");
        assertEquals(2, keyring.generations("penguin"));

        // A new commit is sealed under generation 2, while v0/v1 remain sealed under generation 1.
        service.commit("penguin-library", Branch.DEFAULT, v1.id(), retitle("gen-2 edit"), log);

        // The whole history reads back cleanly — the keyring still holds generation 1 for the old versions
        // and generation 2 for the new one, so rotation caused no downtime and no rewrite.
        assertEquals("gen-2 edit", service.checkout("penguin-library").project().element(book).getAttribute("title"));
        assertEquals("gen-1 edit",
                service.resolve("penguin-library", v1.id()).element(book).getAttribute("title"));
        assertEquals(3, service.getHistory("penguin-library", Branch.DEFAULT).size());
    }

    @Test
    void aReencryptionPassLetsTheOldKeyBeRetired() {
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("before rotation"), log);

        keyring.rotate("penguin"); // generation 2 current; old versions still sealed under generation 1

        // Re-encrypt every stored version under the current key, then retire the superseded generation.
        int rewritten = provider.reencode("penguin-library");
        assertEquals(2, rewritten);
        keyring.retireOldKeys("penguin");
        assertEquals(1, keyring.generations("penguin")); // only the current generation remains

        // Everything still reads — the whole history is now sealed under generation 2.
        assertEquals("before rotation",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));
        assertEquals(2, service.getHistory("penguin-library", Branch.DEFAULT).size());

        // A fresh commit after retirement keeps working, still under the current key.
        var head = service.headOf("penguin-library", Branch.DEFAULT);
        service.commit("penguin-library", Branch.DEFAULT, head, retitle("after retirement"), log);
        assertEquals("after retirement",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));
    }

    @Test
    void retiringAKeyBeforeReencryptingStrandsOldData() {
        Version v0 = service.share("penguin-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("sealed under gen 1"), log);

        // Rotate, then retire the old generation WITHOUT re-encrypting first — the cautionary path.
        keyring.rotate("penguin");
        keyring.retireOldKeys("penguin");

        // The old versions were sealed under generation 1, whose key is now gone: they can't be opened.
        assertThrows(CipherException.class, () -> service.checkout("penguin-library"));
        assertThrows(CipherException.class, () -> service.resolve("penguin-library", v0.id()));
    }

    @Test
    void rotationIsPerTenant() {
        Version p0 = service.share("penguin-library", library(), log);
        Version h0 = service.share("harper-library", library(), log);

        // Rotate only Penguin; Harper is untouched.
        keyring.rotate("penguin");
        assertEquals(2, keyring.generations("penguin"));
        assertEquals(1, keyring.generations("harper"));

        // Penguin writes under its new key; Harper keeps writing under its original, unrotated key.
        service.commit("penguin-library", Branch.DEFAULT, p0.id(), retitle("penguin gen-2"), log);
        service.commit("harper-library", Branch.DEFAULT, h0.id(), retitle("harper gen-1"), log);

        // Both tenants read their own data correctly — one tenant's rotation never disturbs another's.
        assertEquals("penguin gen-2",
                service.checkout("penguin-library").project().element(book).getAttribute("title"));
        assertEquals("harper gen-1",
                service.checkout("harper-library").project().element(book).getAttribute("title"));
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
