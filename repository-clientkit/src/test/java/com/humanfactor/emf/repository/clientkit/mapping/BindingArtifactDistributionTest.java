package com.humanfactor.emf.repository.clientkit.mapping;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * {@link BindingArtifactDistribution} publishes a project's metamodel from its registered {@link MetamodelBinding}'s
 * {@link MetamodelBinding#metamodelArtifact() distributable artifact} — the client half of ADR 0013's
 * self-provisioned server conformance, so the existing share flow auto-uploads the schema. It serves the
 * distribution-out direction only; {@link BindingArtifactDistribution#register} is a no-op.
 */
class BindingArtifactDistributionTest {

    private static final byte[] SCHEMA = "{\"$grammar\":\"vellum/rubric/1\"}".getBytes();

    /** A fake binding that ships an artifact — mirrors {@code MetamodelBindingsTest.binding}, with a non-empty artifact. */
    private static MetamodelBinding<Object> binding(String id, MetamodelArtifact artifact) {
        ModelMapper<Object> mapper = new ModelMapper<>() {
            @Override public String metamodelId() {
                return id;
            }
            @Override public ContentType contentType() {
                return ContentType.of("test", id);
            }
            @Override public Project toProject(Object model) {
                return new InMemoryProject();
            }
            @Override public Object toModel(Project project) {
                return new Object();
            }
        };
        return new MetamodelBinding<>() {
            @Override public String metamodelId() {
                return id;
            }
            @Override public ModelMapper<Object> mapper() {
                return mapper;
            }
            @Override public ChangeFidelity changeFidelity() {
                return ChangeFidelity.SNAPSHOT_DIFF;
            }
            @Override public Optional<ChangeRecorder> liveRecorder(Object model) {
                return Optional.empty();
            }
            @Override public Optional<FeatureConflictPolicy> conflictPolicy(Object model) {
                return Optional.empty();
            }
            @Override public Optional<MetamodelArtifact> metamodelArtifact() {
                return Optional.ofNullable(artifact);
            }
        };
    }

    @Test
    void publishesTheArtifactBytesOfARegisteredBinding() {
        MetamodelBindings registry = new MetamodelBindings(List.of());
        registry.register(binding("m1", new MetamodelArtifact("m1", MetamodelArtifact.RUBRIC_JSON, SCHEMA)));

        MetamodelDistribution.Access access = new BindingArtifactDistribution(registry);

        assertTrue(access.isRegistered("m1"));
        assertArrayEquals(SCHEMA, access.metamodelFor("m1"), "publishes the registered binding's artifact bytes");
    }

    @Test
    void unknownIdIsNeitherRegisteredNorPublishable() {
        MetamodelDistribution.Access access = new BindingArtifactDistribution(new MetamodelBindings(List.of()));

        assertFalse(access.isRegistered("nope"));
        assertNull(access.metamodelFor("nope"), "an unresolved id has no bytes to publish");
    }

    @Test
    void aBindingWithoutAnArtifactPublishesNothing() {
        MetamodelBindings registry = new MetamodelBindings(List.of());
        registry.register(binding("bare", null)); // registered, but ships no distributable definition

        MetamodelDistribution.Access access = new BindingArtifactDistribution(registry);

        assertTrue(access.isRegistered("bare"), "the binding is registered");
        assertNull(access.metamodelFor("bare"), "but with no artifact there is nothing to publish");
    }

    @Test
    void registerIsDistributionOutOnly() {
        MetamodelDistribution.Access access = new BindingArtifactDistribution(new MetamodelBindings(List.of()));

        assertTrue(access.register(SCHEMA).isEmpty(), "this share-time source does not reconstruct bindings from bytes");
    }
}
