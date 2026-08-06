package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.retention.InMemoryArchiveSink;
import com.humanfactor.emf.repository.admin.retention.MaxHistoryLengthRetentionPolicy;
import com.humanfactor.emf.repository.admin.retention.RetentionExecutor;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.codec.IntegrityVerifier;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link RetentionExecutor} (production-readiness PROD-09): a re-baseline prune keeps every branch
 * head resolvable and the store integrity-clean, orphan rows are GC'd, versions required to resolve are never
 * removed, and every prune is archived and audited.
 */
class RetentionExecutorTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage retitle(String from, String to) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", from, to)), log);
    }

    /** Builds a project with 12 commits (seq 0..12), snapshots at seq 5 and 10 (interval 5). */
    private RepositoryService seeded(InMemoryPersistenceProvider store) {
        RepositoryService svc = new RepositoryService(store);
        VersionId head = svc.share("lib", bookProject(), log).id();
        String prev = null;
        for (int i = 1; i <= 12; i++) {
            String title = "t" + i;
            head = svc.commit("lib", Branch.DEFAULT, head, retitle(prev, title), log).id();
            prev = title;
        }
        return svc;
    }

    @Test
    void pruneKeepsHeadResolvableAndTheStoreIntegrityClean() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        RepositoryService svc = seeded(store);
        InMemoryArchiveSink archive = new InMemoryArchiveSink();
        InMemoryAuditLog audit = new InMemoryAuditLog();

        RetentionExecutor executor = new RetentionExecutor(store, archive, audit);
        RetentionExecutor.Report report = executor.execute("lib", Branch.DEFAULT,
                new MaxHistoryLengthRetentionPolicy(3));

        // Old interior history pruned; the stranded old root GC'd.
        assertTrue(report.pruned().size() >= 8, "pruned " + report.pruned().size());
        assertFalse(report.orphansCollected().isEmpty(), "the re-baseline stranded the old root");

        // The head still resolves to the correct materialized model — the safety invariant.
        assertEquals("t12", svc.checkout("lib", Branch.DEFAULT).project().element(book).getAttribute("title"));

        // ...and the pruned store is structurally sound (the snapshot anchor is a valid re-baseline root).
        assertTrue(new IntegrityVerifier(store).verify().ok(),
                new IntegrityVerifier(store).verify().problems().toString());
    }

    @Test
    void everyPrunedVersionIsArchivedAndAudited() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        seeded(store);
        InMemoryArchiveSink archive = new InMemoryArchiveSink();
        InMemoryAuditLog audit = new InMemoryAuditLog();

        RetentionExecutor.Report report = new RetentionExecutor(store, archive, audit)
                .execute("lib", Branch.DEFAULT, new MaxHistoryLengthRetentionPolicy(3));

        for (VersionId id : report.pruned()) {
            assertTrue(archive.contains("lib", id), "pruned version not archived: " + id);
        }
        for (VersionId id : report.orphansCollected()) {
            assertTrue(archive.contains("lib", id), "orphan not archived: " + id);
        }
        long removalEvents = audit.events().stream()
                .filter(e -> e.action().equals("retention-prune") || e.action().equals("orphan-gc")).count();
        assertEquals(report.total(), removalEvents);
    }

    @Test
    void aVersionRequiredToResolveIsNeverPruned() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        RepositoryService svc = seeded(store);
        VersionId head = svc.headOf("lib", Branch.DEFAULT);
        VersionId headPrev = store.version("lib", head).previous(); // required to replay the head

        InMemoryArchiveSink archive = new InMemoryArchiveSink();
        InMemoryAuditLog audit = new InMemoryAuditLog();
        // A hostile policy that tries to prune a version the head needs to resolve.
        RetentionExecutor.Report report = new RetentionExecutor(store, archive, audit)
                .execute("lib", Branch.DEFAULT, history -> List.of(headPrev));

        assertTrue(report.skippedUnsafe().contains(headPrev), "required version must be skipped, not pruned");
        assertFalse(report.pruned().contains(headPrev));
        // It is still there and the head still resolves.
        assertEquals("t12", svc.checkout("lib", Branch.DEFAULT).project().element(book).getAttribute("title"));
    }

    @Test
    void orphanRowsFromaCrashWindowAreCollected() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        RepositoryService svc = seeded(store);
        VersionId head = svc.headOf("lib", Branch.DEFAULT);

        // Simulate insert-before-advance crash debris: a version appended, but the branch head never advanced.
        VersionId orphanId = VersionId.of("orphan-1");
        store.append("lib", new Version(orphanId, Branch.DEFAULT, 99, head, null,
                new ChangePackage(List.of(new AttributeOperation(book, "title", "t12", "ghost")), log), null));

        InMemoryArchiveSink archive = new InMemoryArchiveSink();
        InMemoryAuditLog audit = new InMemoryAuditLog();
        RetentionExecutor.Report report = new RetentionExecutor(store, archive, audit).collectOrphans("lib");

        assertTrue(report.orphansCollected().contains(orphanId));
        assertTrue(archive.contains("lib", orphanId));
        // The real history is untouched and still resolves.
        assertEquals("t12", svc.checkout("lib", Branch.DEFAULT).project().element(book).getAttribute("title"));
    }
}
