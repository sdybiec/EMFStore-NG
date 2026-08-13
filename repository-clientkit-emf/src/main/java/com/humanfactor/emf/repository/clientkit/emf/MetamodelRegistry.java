package com.humanfactor.emf.repository.clientkit.emf;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;

/**
 * A metamodel registry for the reflective editor (M2; drill-down {@code vellum-rcp-emf-onboarding.md} §2): resolves a
 * model's metamodel {@link EPackage} from its namespace URI, whether that metamodel is a generated bundle (in EMF's
 * global {@link EPackage.Registry}) or a dynamic {@code .ecore} loaded at runtime. {@link #load} reads an
 * {@code .ecore} through {@link EmfModelMapper#loadMetamodel} — the same loader the mapper uses to materialize models
 * — and registers every reachable package ({@link EmfTypes#reachable}) so a metamodel and the packages it references
 * both resolve. {@link #resolve} checks the loaded metamodels first, then falls back to the global registry.
 *
 * <p>Lives in the client-kit EMF layer (ADR 0005), server-free, so it is headless-testable and reusable by any client
 * — the RCP workbench binds its {@code MetamodelResolver} to an instance of this registry. The map-touching methods
 * are {@code synchronized} so the workbench singleton is safe to register into from a background thread (e.g. the
 * startup registrar that pre-loads the bundled sample metamodels) while the UI thread resolves.
 */
public final class MetamodelRegistry {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final Map<String, EPackage> byNsUri = new LinkedHashMap<>();

    /** Registers {@code metamodel} and every package it reaches, keyed by namespace URI. Fluent. */
    public synchronized MetamodelRegistry register(EPackage metamodel) {
        for (EPackage reachable : EmfTypes.reachable(metamodel)) {
            if (reachable.getNsURI() != null) {
                byNsUri.put(reachable.getNsURI(), reachable);
            }
        }
        return this;
    }

    /** Loads every {@code EPackage} in the {@code .ecore} at {@code ecoreUri} and registers it. Fluent. */
    public synchronized MetamodelRegistry load(URI ecoreUri) {
        for (EPackage metamodel : mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri)) {
            register(metamodel);
        }
        return this;
    }

    /** The metamodel for {@code nsUri}: a loaded one first, else EMF's global registry, else empty. */
    public synchronized Optional<EPackage> resolve(String nsUri) {
        if (nsUri == null || nsUri.isBlank()) {
            return Optional.empty();
        }
        EPackage loaded = byNsUri.get(nsUri);
        if (loaded != null) {
            return Optional.of(loaded);
        }
        return Optional.ofNullable(EPackage.Registry.INSTANCE.getEPackage(nsUri));
    }

    /** The namespace URIs registered in this registry (not counting the global-registry fallback). */
    public synchronized Set<String> registeredNsUris() {
        return new LinkedHashSet<>(byNsUri.keySet());
    }

    /** Whether a metamodel is available for {@code nsUri} (loaded here or globally registered). */
    public synchronized boolean isRegistered(String nsUri) {
        return resolve(nsUri).isPresent();
    }
}
