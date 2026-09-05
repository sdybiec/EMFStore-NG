package com.humanfactor.emf.repository.clientkit.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The framework-neutral {@link MetamodelBindings} registry (ADR 0011): resolves a binding from a registered instance,
 * a bare-id provider (JSON-LD-style), or a byte-artifact provider (EMF-style), memoizes the result, and exposes the
 * {@link ModelMapperResolver} view; an unknown id resolves to empty (the neutral-substrate fallback).
 */
class MetamodelBindingsTest {

    private static MetamodelBinding<Object> binding(String id) {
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
                return Optional.empty();
            }
        };
    }

    @Test
    void registeredBindingResolvesByIdAndAsMapperResolver() {
        MetamodelBindings registry = new MetamodelBindings(List.of());
        MetamodelBinding<Object> binding = binding("m1");
        registry.register(binding);

        assertSame(binding, registry.forId("m1").orElseThrow());
        assertTrue(registry.forId("unknown").isEmpty()); // neutral-substrate fallback

        ModelMapperResolver resolver = registry.asModelMapperResolver();
        assertEquals("m1", resolver.resolve("m1").orElseThrow().metamodelId());
        assertTrue(resolver.resolve("unknown").isEmpty());
    }

    @Test
    void bareIdProviderBindsAndMemoizes() {
        MetamodelBindingProvider provider = new MetamodelBindingProvider() {
            @Override public String framework() {
                return "fake-ctx";
            }
            @Override public Optional<MetamodelBinding<?>> bind(String metamodelId) {
                return metamodelId.startsWith("ctx:") ? Optional.of(binding(metamodelId)) : Optional.empty();
            }
        };
        MetamodelBindings registry = new MetamodelBindings(List.of(provider));

        MetamodelBinding<?> first = registry.forId("ctx:a").orElseThrow();
        assertSame(first, registry.forId("ctx:a").orElseThrow()); // memoized — same instance next lookup
        assertTrue(registry.forId("ctx:").isEmpty() || registry.forId("other").isEmpty());
        assertEquals(List.of("fake-ctx"), registry.frameworks());
    }

    @Test
    void artifactProviderBindsByFormatThenRegistersUnderId() {
        MetamodelBindingProvider provider = new MetamodelBindingProvider() {
            @Override public String framework() {
                return "fake-fmt";
            }
            @Override public Optional<MetamodelBinding<?>> bind(MetamodelArtifact metamodel) {
                return "fmt".equals(metamodel.format())
                        ? Optional.of(binding(metamodel.metamodelId()))
                        : Optional.empty();
            }
        };
        MetamodelBindings registry = new MetamodelBindings(List.of(provider));

        MetamodelBinding<?> bound = registry.forMetamodel(new MetamodelArtifact("m2", "fmt", new byte[] {1})).orElseThrow();
        assertEquals("m2", bound.metamodelId());
        assertTrue(registry.forMetamodel(new MetamodelArtifact("m3", "other", new byte[0])).isEmpty());

        // once bound from the artifact, a later bare-id lookup returns the same memoized binding
        assertSame(bound, registry.forId("m2").orElseThrow());
    }
}
