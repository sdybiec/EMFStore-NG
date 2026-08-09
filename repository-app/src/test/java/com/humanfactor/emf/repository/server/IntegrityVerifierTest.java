package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.codec.IntegrityVerifier;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.humanfactor.emf.repository.api.backup.IntegrityReport;
import com.humanfactor.emf.repository.api.backup.IntegrityProblem;

/**
 * Unit coverage for {@link IntegrityVerifier} (production-readiness PROD-05): a sound store passes, and the
 * static chain check catches every way a version graph can be malformed — a missing/extra root, a dangling
 * parent link, and duplicate sequences.
 */
class IntegrityVerifierTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

    private ChangePackage cp() {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, "t")), log);
    }

    private Version version(String id, int seq, String previous) {
        return new Version(VersionId.of(id), Branch.DEFAULT, seq,
                previous == null ? null : VersionId.of(previous), null, cp(), null);
    }

    @Test
    void aSoundLiveStorePasses() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        RepositoryService svc = new RepositoryService(store);
        Version v0 = svc.share("lib", bookProject(), log);
        svc.commit("lib", Branch.DEFAULT, v0.id(),
                new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log), log);

        assertTrue(new IntegrityVerifier(store).verify().ok());
    }

    @Test
    void twoRootsAreFlagged() {
        List<Version> versions = List.of(version("a", 0, null), version("b", 0, null));
        List<IntegrityProblem> problems = IntegrityVerifier.checkChain("lib", versions);
        assertTrue(problems.stream().anyMatch(p -> p.detail().contains("exactly one root")));
    }

    @Test
    void aDanglingPreviousIsFlagged() {
        // v1 claims a parent 'ghost' that is not in the set.
        List<Version> versions = List.of(version("v0", 0, null), version("v1", 1, "ghost"));
        List<IntegrityProblem> problems = IntegrityVerifier.checkChain("lib", versions);
        assertFalse(problems.isEmpty());
        assertTrue(problems.stream().anyMatch(p -> p.detail().contains("dangling previous")));
    }

    @Test
    void duplicateSequencesAreFlagged() {
        List<Version> versions = List.of(version("v0", 0, null), version("v1", 0, "v0"));
        List<IntegrityProblem> problems = IntegrityVerifier.checkChain("lib", versions);
        assertTrue(problems.stream().anyMatch(p -> p.detail().contains("duplicate sequence")));
    }

    @Test
    void aBranchHeadPointingAtaMissingVersionIsFlagged() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        RepositoryService svc = new RepositoryService(store);
        svc.share("lib", bookProject(), log);
        // Corrupt: point a new branch head at a version that was never stored.
        store.addBranch("lib", new Branch("rogue", VersionId.of("nope")));

        IntegrityReport report = new IntegrityVerifier(store).verify();
        assertFalse(report.ok());
        assertTrue(report.problems().stream().anyMatch(p -> p.detail().contains("rogue")));
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }
}
