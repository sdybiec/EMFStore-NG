package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceException;
import com.humanfactor.emf.repository.server.persistence.StoreBackup;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Backup → restore round trip for {@link StoreBackup} (production-readiness PROD-05): a store with real
 * history and branches is archived and rebuilt into a fresh provider, and the restored store resolves to the
 * same models — the disaster-recovery path for the durable store.
 */
class StoreBackupTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }

    @Test
    void backupThenRestoreReproducesHistoryBranchesAndModels() {
        InMemoryPersistenceProvider source = new InMemoryPersistenceProvider();
        RepositoryService svc = new RepositoryService(source);
        Version v0 = svc.share("lib", bookProject(), log);
        Version v1 = svc.commit("lib", Branch.DEFAULT, v0.id(), retitle("EMF"), log);
        svc.createBranch("lib", v1.id(), "feature");
        svc.share("other", bookProject(), log); // a second project, to prove multi-project backup

        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        StoreBackup backup = new StoreBackup(new BinaryVersionCodec());
        backup.backup(source, archive);

        InMemoryPersistenceProvider restored = new InMemoryPersistenceProvider();
        backup.restore(new ByteArrayInputStream(archive.toByteArray()), restored);

        RepositoryService restoredSvc = new RepositoryService(restored);
        // Same head, same materialized model, same history depth, same branches — on the fresh store.
        assertEquals(v1.id(), restoredSvc.headOf("lib", Branch.DEFAULT));
        assertEquals("EMF", restoredSvc.checkout("lib", Branch.DEFAULT).project().element(book).getAttribute("title"));
        assertEquals(2, restoredSvc.getHistory("lib", Branch.DEFAULT).size());
        assertTrue(restored.branches("lib").stream().anyMatch(b -> b.name().equals("feature")));
        assertEquals(v1.id(), restored.branch("lib", "feature").head());
        assertTrue(restored.hasProject("other"));
    }

    @Test
    void backupCarriesTheProjectMetamodelIdAcrossRestore() {
        // ADR 0008: the metamodel id recorded at share time must survive backup/restore, so a restored project
        // still opens with no prompt. A project with no id restores with none (the legacy fallback path).
        InMemoryPersistenceProvider source = new InMemoryPersistenceProvider();
        RepositoryService svc = new RepositoryService(source);
        svc.share("lib", bookProject(), log);
        source.setMetamodel("lib", "http://example.org/library");
        svc.share("plain", bookProject(), log); // no metamodel id recorded

        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        StoreBackup backup = new StoreBackup(new BinaryVersionCodec());
        backup.backup(source, archive);

        InMemoryPersistenceProvider restored = new InMemoryPersistenceProvider();
        backup.restore(new ByteArrayInputStream(archive.toByteArray()), restored);

        assertEquals("http://example.org/library", restored.metamodel("lib").orElse(null));
        assertTrue(restored.metamodel("plain").isEmpty());
    }

    @Test
    void restoreRebuildsForwardChildLinks() {
        // append() must relink each parent's next() list on restore, so getChanges (which walks forward)
        // works on the restored store exactly as on the original.
        InMemoryPersistenceProvider source = new InMemoryPersistenceProvider();
        RepositoryService svc = new RepositoryService(source);
        Version v0 = svc.share("lib", bookProject(), log);
        Version v1 = svc.commit("lib", Branch.DEFAULT, v0.id(), retitle("EMF"), log);

        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        StoreBackup backup = new StoreBackup(new BinaryVersionCodec());
        backup.backup(source, archive);
        InMemoryPersistenceProvider restored = new InMemoryPersistenceProvider();
        backup.restore(new ByteArrayInputStream(archive.toByteArray()), restored);

        Version restoredRoot = restored.version("lib", v0.id());
        assertEquals(List.of(v1.id()), restoredRoot.next());
    }

    @Test
    void verifyPassesForaSoundArchive() {
        InMemoryPersistenceProvider source = new InMemoryPersistenceProvider();
        RepositoryService svc = new RepositoryService(source);
        Version v0 = svc.share("lib", bookProject(), log);
        svc.commit("lib", Branch.DEFAULT, v0.id(), retitle("EMF"), log);

        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        StoreBackup backup = new StoreBackup(new BinaryVersionCodec());
        backup.backup(source, archive);

        assertTrue(backup.verify(new ByteArrayInputStream(archive.toByteArray())).ok());
    }

    @Test
    void aCorruptArchiveIsRejected() {
        StoreBackup backup = new StoreBackup(new BinaryVersionCodec());
        byte[] garbage = {'X', 'Y', 0, 0};
        assertThrows(PersistenceException.class,
                () -> backup.restore(new ByteArrayInputStream(garbage), new InMemoryPersistenceProvider()));
    }
}
