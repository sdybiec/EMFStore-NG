package com.humanfactor.emf.repository.it.integrity;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.server.SoftConflictService;
import com.humanfactor.emf.repository.integrity.IntegrityChecker;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.ReferentialIntegrityConstraint;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntegrityTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId ghost = ModelElementId.fromString("ghost");

    @Test
    void referentialIntegrityFlagsDanglingReference() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.references("writtenBy").add(ghost); // target not in the project
        p.addElement(b);

        List<IntegrityViolation> violations = new ReferentialIntegrityConstraint().check(p);
        assertEquals(1, violations.size());
        assertEquals("referential-integrity", violations.get(0).constraint());
        assertTrue(violations.get(0).elements().contains(ghost));
    }

    @Test
    void cleanProjectHasNoViolations() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        assertTrue(new IntegrityChecker(new ReferentialIntegrityConstraint()).check(p).isEmpty());
    }

    @Test
    void softConflictServiceChecksAResolvedVersion() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        LogMessage log = new LogMessage("scott", Instant.EPOCH, "m");
        engine.share("proj", initial, log);
        // commit a dangling reference (writtenBy -> ghost, which is never created)
        Version v1 = engine.commit("proj", new ChangePackage(
                List.of(new SingleReferenceOperation(book, "writtenBy", null, ghost)), log), log);

        SoftConflictService service = new SoftConflictService(engine,
                new IntegrityChecker(new ReferentialIntegrityConstraint()));
        assertEquals(1, service.checkVersion("proj", v1.id()).size());
        assertEquals(1, service.checkBranch("proj", Branch.DEFAULT).size());
    }
}
