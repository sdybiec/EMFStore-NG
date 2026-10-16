package com.humanfactor.emf.repository.it.rubric;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricMetamodelBinding;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricParser;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricValidator;
import com.humanfactor.emf.repository.clientkit.mapping.BindingArtifactDistribution;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindings;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelDistribution;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validation.ConformanceValidatorFactory;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * End-to-end for ADR 0013's <b>client auto-upload at share</b>: a real {@link RubricMetamodelBinding} published through
 * the neutral {@link MetamodelDistribution} seam by a {@link BindingArtifactDistribution} yields exactly the
 * {@code rubric-json} bytes the server's {@link ConformanceValidatorFactory} reconstructs a rejecting validator from.
 * This closes the loop the two halves ({@code RubricServerArtifactProvisioningTest} on the server, the binding on the
 * client) leave implicit: what the share flow uploads is what self-provisioned conformance enforces.
 */
class RubricShareAutoUploadTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b1");
    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "commit");

    private static final String RUBRIC_JSON = """
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/lib/1",
              "enums": { "Color": ["RED", "GREEN", "BLUE"] },
              "classes": {
                "Book": { "features": {
                  "title": { "attr": "string", "required": true },
                  "color": { "attr": "Color" } } } } }""";

    private static final byte[] SOURCE = RUBRIC_JSON.getBytes(StandardCharsets.UTF_8);
    private static final Rubric RUBRIC = RubricParser.parse(RUBRIC_JSON);

    /** The generic reconstruction the server holds — parse any bytes as a Rubric, else not mine. */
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

    @Test
    void aBoundBindingPublishesTheRubricJsonTheServerEnforcesFrom() {
        // Client: register the real Rubric binding and expose it through the share-time distribution seam.
        MetamodelBindings bindings = new MetamodelBindings(List.of());
        bindings.register(new RubricMetamodelBinding(RUBRIC, SOURCE));
        MetamodelDistribution.Access publisher = new BindingArtifactDistribution(bindings);

        // This is exactly what WorkspaceActions.publishMetamodel uploads at share, keyed by the recorded metamodel id.
        byte[] published = publisher.metamodelFor(RUBRIC.id());
        assertNotNull(published, "the binding auto-publishes its schema at share");
        assertArrayEquals(SOURCE, published, "the published bytes are the binding's rubric-json artifact");

        // Server: self-provision conformance from those uploaded bytes — nothing registered per project.
        RepositoryService svc =
                new RepositoryService(new InMemoryPersistenceProvider()).withConformanceFactory(RUBRIC_FACTORY)
                        // REJECT, declared rather than inherited: FLAG is the default since ADR 0019, and the
                        // point here is that the reconstructed validator actually refuses.
                        .withConformancePolicy(ConformancePolicy.REJECT_EVERY_WRITER);
        Version v0 = svc.share("lib", seed(), LOG, RUBRIC.id());
        svc.uploadMetamodel("lib", published); // the very bytes the client published

        assertThrows(ValidationException.class,
                () -> svc.commit("lib", Branch.DEFAULT, v0.id(), setColor("PURPLE"), LOG, "owner"),
                "a value outside the shipped enum is rejected by the reconstructed validator");
        assertEquals(v0.id(), svc.headOf("lib", Branch.DEFAULT), "the non-conformant commit did not advance the head");

        Version v1 = svc.commit("lib", Branch.DEFAULT, v0.id(), setColor("GREEN"), LOG, "owner");
        assertEquals(v1.id(), svc.headOf("lib", Branch.DEFAULT), "a conformant commit advances against the shipped schema");
    }

    @Test
    void anUnboundIdPublishesNothingToUpload() {
        MetamodelDistribution.Access publisher = new BindingArtifactDistribution(new MetamodelBindings(List.of()));
        // publishMetamodel guards on a null return and simply skips the upload — the project shares ungoverned.
        assertEquals(null, publisher.metamodelFor("https://example.org/unbound"));
    }
}
