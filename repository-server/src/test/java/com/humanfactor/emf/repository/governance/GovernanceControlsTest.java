package com.humanfactor.emf.repository.governance;

import com.humanfactor.emf.repository.security.ResidencyViolationException;

import com.humanfactor.emf.repository.admin.retention.ArchiveSink;
import com.humanfactor.emf.repository.admin.retention.InMemoryArchiveSink;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.retention.MaxHistoryLengthRetentionPolicy;
import com.humanfactor.emf.repository.admin.retention.RetentionExecutor;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Data-residency guard and legal-hold-overrides-retention (production-readiness PROD-16).
 */
class GovernanceControlsTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

    @Test
    void residencyGuardRefusesTheWrongRegion() {
        ResidencyRegistry registry = new ResidencyRegistry("eu-west")
                .pin("acme", "us-east")
                .pin("euCo", "eu-west");

        // acme is pinned to us-east; this eu-west node must refuse it.
        assertFalse(registry.servable("acme"));
        assertThrows(ResidencyViolationException.class, () -> registry.requireServable("acme"));

        // euCo is in-region; an unpinned tenant is servable anywhere.
        registry.requireServable("euCo");
        registry.requireServable("unpinned");
        assertTrue(registry.servable("euCo"));
    }

    @Test
    void legalHoldOverridesRetention() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        RepositoryService svc = new RepositoryService(store);
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        VersionId head = svc.share("lib", p, log).id();
        for (int i = 1; i <= 12; i++) {
            head = svc.commit("lib", Branch.DEFAULT, head,
                    new ChangePackage(List.of(new AttributeOperation(book, "n", null, "v" + i)), log), log).id();
        }
        int before = store.versionCount("lib");

        LegalHoldRegistry holds = new LegalHoldRegistry();
        holds.place("lib"); // project on legal hold

        ArchiveSink archive = new InMemoryArchiveSink();
        InMemoryAuditLog audit = new InMemoryAuditLog();
        RetentionExecutor.Report report = new RetentionExecutor(store, archive, audit).withLegalHolds(holds)
                .execute("lib", Branch.DEFAULT, new MaxHistoryLengthRetentionPolicy(3));

        // Nothing pruned — legal hold wins over the retention policy.
        assertEquals(0, report.total());
        assertEquals(before, store.versionCount("lib"));
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("retention-skipped-legal-hold")));

        // Release the hold → retention now prunes.
        holds.release("lib");
        RetentionExecutor.Report after = new RetentionExecutor(store, archive, audit).withLegalHolds(holds)
                .execute("lib", Branch.DEFAULT, new MaxHistoryLengthRetentionPolicy(3));
        assertTrue(after.total() > 0);
    }
}
