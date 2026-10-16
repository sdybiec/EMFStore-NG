package com.humanfactor.emf.repository.it.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validation.ConformanceValidatorFactory;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Self-provisioned server-side conformance from a <b>shipped metamodel artifact</b> (ADR 0013 step 4, the
 * artifact-distribution follow-on): the client uploads the project's {@code rubric-json} at share, and the server
 * reconstructs the validator from those stored bytes via a generic {@link ConformanceValidatorFactory} — no validator
 * is registered per project. A commit that would violate the shipped schema is rejected; a project that ships no
 * artifact is ungoverned.
 */
class RubricServerArtifactProvisioningTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b1");
    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "commit");

    private static final String RUBRIC_JSON = """
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/lib/1",
              "enums": { "Color": ["RED", "GREEN", "BLUE"] },
              "classes": {
                "Book": { "features": {
                  "title": { "attr": "string", "required": true },
                  "color": { "attr": "Color" } } } } }""";

    private static final Rubric RUBRIC = RubricParser.parse(RUBRIC_JSON);

    /** A generic factory: build a RubricValidator from any bytes that parse as a Rubric, else empty. */
    private static final ConformanceValidatorFactory RUBRIC_FACTORY = (metamodelId, artifact) -> {
        try {
            return Optional.of(RubricValidator.of(RubricParser.parse(new String(artifact, StandardCharsets.UTF_8))));
        } catch (RuntimeException notRubric) {
            return Optional.empty();
        }
    };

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

    private static RepositoryService serviceWithFactory() {
        return new RepositoryService(new InMemoryPersistenceProvider()).withConformanceFactory(RUBRIC_FACTORY)
                // REJECT, declared rather than inherited: the server's default posture is FLAG (accept and
                // record) since ADR 0019, and every assertThrows below is about the refusal, so the posture
                // these tests mean has to be the one they install.
                .withConformancePolicy(ConformancePolicy.REJECT_EVERY_WRITER);
    }

    @Test
    void aProjectThatShippedItsRubricIsEnforcedFromTheStoredArtifact() {
        RepositoryService svc = serviceWithFactory();
        Version v0 = svc.share("lib", seed(), LOG, RUBRIC.id());        // records the metamodel id
        svc.uploadMetamodel("lib", RUBRIC_JSON.getBytes(StandardCharsets.UTF_8)); // ships the definition

        // No validator was registered for "lib" — the server reconstructs it from the uploaded bytes.
        assertThrows(ValidationException.class,
                () -> svc.commit("lib", Branch.DEFAULT, v0.id(), setColor("PURPLE"), LOG, "owner"));
        assertEquals(v0.id(), svc.headOf("lib", Branch.DEFAULT), "the non-conformant commit was rejected");

        Version v1 = svc.commit("lib", Branch.DEFAULT, v0.id(), setColor("GREEN"), LOG, "owner");
        assertEquals(v1.id(), svc.headOf("lib", Branch.DEFAULT), "the conformant commit advanced the head");
    }

    @Test
    void aProjectThatShippedNoArtifactIsUngoverned() {
        RepositoryService svc = serviceWithFactory();
        Version v0 = svc.share("plain", seed(), LOG, RUBRIC.id()); // records an id but uploads no content
        // No stored artifact => the factory has nothing to build from => structural checks only.
        Version v1 = svc.commit("plain", Branch.DEFAULT, v0.id(), setColor("PURPLE"), LOG, "owner");
        assertEquals(v1.id(), svc.headOf("plain", Branch.DEFAULT), "with no shipped schema, the change commits");
    }
}
