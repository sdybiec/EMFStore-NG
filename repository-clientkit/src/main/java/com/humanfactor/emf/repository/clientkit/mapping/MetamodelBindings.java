package com.humanfactor.emf.repository.clientkit.mapping;

import com.humanfactor.emf.repository.validate.ModelValidator;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The framework-neutral registry that resolves a {@link MetamodelBinding} from a metamodel id (ADR 0011) — the concrete
 * home the {@link ModelMapperResolver} seam (ADR 0008) was reserved for. It composes explicitly-registered bindings
 * with {@link MetamodelBindingProvider}s discovered via {@link ServiceLoader}, so a consumer with an EMF or JSON-LD
 * binding jar on its classpath resolves those metamodels automatically, while an unknown id resolves to empty — the
 * signal to fall back to the neutral substrate.
 *
 * <p>Resolution is memoized: a binding built from a provider (or explicitly registered) is reused on the next lookup of
 * the same id, so a checkout and later opens share one binding instance.
 */
public final class MetamodelBindings {

    private final List<MetamodelBindingProvider> providers;
    private final Map<String, MetamodelBinding<?>> byId = new ConcurrentHashMap<>();

    public MetamodelBindings(List<MetamodelBindingProvider> providers) {
        this.providers = List.copyOf(providers);
    }

    /** A registry over the {@link MetamodelBindingProvider}s discovered on the classpath via {@link ServiceLoader}. */
    public static MetamodelBindings serviceLoaded() {
        List<MetamodelBindingProvider> discovered = ServiceLoader.load(MetamodelBindingProvider.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        return new MetamodelBindings(discovered);
    }

    /** Register a ready-built binding, keyed by its {@link MetamodelBinding#metamodelId()} (overrides any prior one). */
    public MetamodelBindings register(MetamodelBinding<?> binding) {
        byId.put(binding.metamodelId(), binding);
        return this;
    }

    /**
     * The binding for {@code metamodelId}: a registered one, else the first provider that binds it from the bare id
     * (a framework needing no metamodel blob, like JSON-LD). Empty when none resolves — resolve from a distributed
     * definition via {@link #forMetamodel} instead, or fall back to the neutral substrate.
     */
    public Optional<MetamodelBinding<?>> forId(String metamodelId) {
        MetamodelBinding<?> registered = byId.get(metamodelId);
        if (registered != null) {
            return Optional.of(registered);
        }
        for (MetamodelBindingProvider provider : providers) {
            Optional<MetamodelBinding<?>> bound = provider.bind(metamodelId);
            if (bound.isPresent()) {
                byId.put(metamodelId, bound.get());
                return bound;
            }
        }
        return Optional.empty();
    }

    /**
     * The binding for a distributed metamodel definition: a binding already registered under its id, else the first
     * provider that understands the artifact's {@link MetamodelArtifact#format() format} (e.g. EMF parsing {@code
     * .ecore} bytes). Empty when no provider handles that format.
     */
    public Optional<MetamodelBinding<?>> forMetamodel(MetamodelArtifact metamodel) {
        MetamodelBinding<?> registered = byId.get(metamodel.metamodelId());
        if (registered != null) {
            return Optional.of(registered);
        }
        for (MetamodelBindingProvider provider : providers) {
            Optional<MetamodelBinding<?>> bound = provider.bind(metamodel);
            if (bound.isPresent()) {
                byId.put(metamodel.metamodelId(), bound.get());
                return bound;
            }
        }
        return Optional.empty();
    }

    /** This registry as the ADR 0008 {@link ModelMapperResolver} — the mapper of the binding resolved by bare id. */
    public ModelMapperResolver asModelMapperResolver() {
        return metamodelId -> forId(metamodelId).map(MetamodelBinding::mapper);
    }

    /**
     * The instance-conformance {@link ModelValidator} contributed by the binding for {@code metamodel} (ADR 0013), or
     * empty when no provider handles that format or the binding contributes no validator. Install the result on a
     * commit path — {@code SynchronizationController.withPreCommitValidator}, or
     * {@code ControllerSyncGateway.withPreCommitValidator} — to reject a non-conformant workspace locally, before it
     * is shared.
     *
     * <h2>Why this takes an artifact rather than a metamodel id</h2>
     * It is the sibling of {@link #asModelMapperResolver()} and the obvious signature would have matched it: resolve
     * by bare id. That helper would be dead on arrival. {@link #forId} binds only frameworks whose metamodel needs no
     * separate blob, and of the three families shipped here the only one that contributes a validator at all is
     * Rubric — which cannot be rebuilt from an id, because its rules <em>are</em> its bytes. A by-id validator lookup
     * would therefore return empty for every validator that exists.
     *
     * <p>Recorded because the seam had the shape of a join and none of the join: {@code MetamodelBinding.validator()}
     * produced a validator, {@code withPreCommitValidator} consumed one, the consumer's javadoc said the binding
     * supplied it, and no line in the tree connected them. Sizing the helper by which family actually has a validator
     * is the difference between closing that and moving it.
     */
    public Optional<ModelValidator> validatorFor(MetamodelArtifact metamodel) {
        return forMetamodel(metamodel).flatMap(MetamodelBinding::validator);
    }

    /** The framework families of the registered providers (e.g. {@code ["emf", "jsonld"]}) — for diagnostics. */
    public List<String> frameworks() {
        return providers.stream().map(MetamodelBindingProvider::framework).toList();
    }
}
