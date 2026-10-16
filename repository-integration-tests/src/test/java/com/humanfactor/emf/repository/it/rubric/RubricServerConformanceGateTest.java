package com.humanfactor.emf.repository.it.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricParser;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricValidator;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validation.ConformanceRegistry;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * End-to-end proof of ADR 0013's thesis — <b>one validator, many seams</b> — at the server trust boundary (step 4).
 * The same {@link RubricValidator} that runs at the client's pre-commit gate is registered on a real
 * {@link RepositoryService} via {@link ConformanceRegistry}, so a client that bypasses its own gate (or is malicious)
 * still cannot append a version whose resulting state violates the project's Rubric: the server rejects the commit and
 * leaves the head untouched. A conformant change commits normally.
 */
class RubricServerConformanceGateTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b1");
    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "commit");

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/lib/1",
              "enums": { "Color": ["RED", "GREEN", "BLUE"] },
              "classes": {
                "Book": { "features": {
                  "title": { "attr": "string", "required": true },
                  "color": { "attr": "Color" } } } } }""");

    /** A conformant Book: required title present, a valid Color literal. */
    private static Project seed() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(BOOK, "Book");
        b.setAttribute("title", "Engines");
        b.setAttribute("color", "RED");
        p.addElement(b);
        return p;
    }

    private static ChangePackage setColor(String color) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "color", "RED", color)), LOG);
    }

    private static RepositoryService governedService() {
        ConformanceRegistry registry =
                id -> "lib".equals(id) ? Optional.of(RubricValidator.of(RUBRIC)) : Optional.empty();
        return new RepositoryService(new InMemoryPersistenceProvider()).withConformance(registry)
                // REJECT, declared rather than inherited: FLAG is the default since ADR 0019, and the
                // refusal is what this gate is about.
                .withConformancePolicy(ConformancePolicy.REJECT_EVERY_WRITER);
    }

    @Test
    void theServerRejectsaCommitThatWouldViolateTheRubric() {
        RepositoryService svc = governedService();
        Version v0 = svc.share("lib", seed(), LOG);

        // A client sends a change whose resulting state has color "PURPLE" — not a Color literal.
        ValidationException rejected = assertThrows(ValidationException.class,
                () -> svc.commit("lib", Branch.DEFAULT, v0.id(), setColor("PURPLE"), LOG, "owner"));

        assertTrue(rejected.getMessage().contains("metamodel"), "the rejection names the metamodel");
        assertEquals(v0.id(), svc.headOf("lib", Branch.DEFAULT), "the non-conformant commit left the head untouched");
    }

    @Test
    void theServerAcceptsaConformantCommit() {
        RepositoryService svc = governedService();
        Version v0 = svc.share("lib", seed(), LOG);

        Version v1 = svc.commit("lib", Branch.DEFAULT, v0.id(), setColor("GREEN"), LOG, "owner");

        assertEquals(v1.id(), svc.headOf("lib", Branch.DEFAULT), "the conformant commit advanced the head");
    }
}
