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

    /**
     * The binding for a metamodel <b>downloaded from a server</b>: an id and a byte array, with no format tag.
     *
     * <h2>The direction that did not exist</h2>
     * Publishing a metamodel loses its format. {@code MetamodelDistribution.Access} and {@code ContentTypeHandler}
     * both hand over bare {@code byte[]}, the server stores them opaquely keyed by nsURI (ADR 0004/0008 — it never
     * interprets what it holds), and {@link #forMetamodel} needs the format to dispatch on. So a peer could fetch a
     * definition and had no way to turn it back into a binding: {@code BindingArtifactDistribution.register} is a
     * no-op for exactly this reason, recorded as needing "the structured {@code MetamodelArtifact} (id + format),
     * which this share-time source does not carry". Publish worked; checkout did not. Every collaborator the seam
     * offers — the mapper, the live recorder, the conflict policy, the validator — was reachable in production only
     * through {@code metamodelArtifact()}, the one that goes <em>out</em>.
     *
     * <p>This asks each provider under each {@link MetamodelBindingProvider#formats() format it claims to read} and
     * lets the parse decide, then falls back to a bare-id resolve for a framework that needs no blob. Bytes that are
     * not what a format claims fail to parse, and a failed parse is "not mine" rather than an error — an Ecore
     * provider handed Rubric JSON is not a broken provider.
     *
     * <p><b>Two families claiming the same bytes is refused, not resolved.</b> It would mean two frameworks read one
     * definition differently, and picking the first would make the choice depend on {@code ServiceLoader} order —
     * which is to say, on the classpath. That is the kind of thing that works on one machine.
     */
    public Optional<MetamodelBinding<?>> forDefinition(String metamodelId, byte[] definition) {
        MetamodelBinding<?> registered = byId.get(metamodelId);
        if (registered != null) {
            return Optional.of(registered);
        }
        if (definition == null || definition.length == 0) {
            return forId(metamodelId); // nothing to parse — only a bare-id framework can answer
        }
        Map<String, MetamodelBinding<?>> claimed = new java.util.LinkedHashMap<>();
        for (MetamodelBindingProvider provider : providers) {
            for (String format : provider.formats()) {
                bindQuietly(provider, new MetamodelArtifact(metamodelId, format, definition))
                        .ifPresent(binding -> claimed.putIfAbsent(provider.framework(), binding));
            }
        }
        if (claimed.size() > 1) {
            throw new IllegalStateException("the metamodel definition for " + metamodelId + " was claimed by more "
                    + "than one framework " + claimed.keySet() + "; which one binds it would depend on ServiceLoader "
                    + "order, so it is refused rather than guessed");
        }
        if (claimed.size() == 1) {
            MetamodelBinding<?> bound = claimed.values().iterator().next();
            byId.put(metamodelId, bound);
            return Optional.of(bound);
        }
        return forId(metamodelId);
    }

    /** A provider handed bytes that are not its format fails to parse them; that is an answer of "no", not a fault. */
    private static Optional<MetamodelBinding<?>> bindQuietly(MetamodelBindingProvider provider,
                                                             MetamodelArtifact artifact) {
        try {
            return provider.bind(artifact);
        } catch (RuntimeException notThisFormat) {
            return Optional.empty();
        }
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
