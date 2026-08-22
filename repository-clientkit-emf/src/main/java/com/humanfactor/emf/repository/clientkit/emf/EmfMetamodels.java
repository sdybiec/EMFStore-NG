package com.humanfactor.emf.repository.clientkit.emf;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * Serializes {@link EPackage} metamodels to/from {@code .ecore} bytes and registers them into a
 * {@link MetamodelRegistry} — the client-side glue that lets a {@link PortableHistoryBundle} carry a project's
 * metamodel (B(iii); metamodel distribution). A metamodel is <b>data</b> (EClasses/EAttributes), so it round-trips as
 * an {@code .ecore} XMI blob and loads reflectively; no generated code is ever serialized or executed.
 */
public final class EmfMetamodels {

    private static final EmfModelMapper MAPPER = new EmfModelMapper();

    private EmfMetamodels() {
    }

    /**
     * The {@code .ecore} bytes for {@code metamodel} and every package it reaches (excluding the Ecore datatype
     * library itself, which every client already has), keyed by nsURI — suitable for a portable bundle. A copy is
     * serialized so the live, registered package is never detached from its own resource.
     */
    public static Map<String, byte[]> toEcore(EPackage metamodel) {
        Map<String, byte[]> byNsUri = new LinkedHashMap<>();
        for (EPackage reachable : EmfTypes.reachable(metamodel)) {
            String nsUri = reachable.getNsURI();
            if (nsUri == null || EcorePackageNsUri.ECORE.equals(nsUri)) {
                continue; // the Ecore metamodel is ubiquitous — never bundle it
            }
            byNsUri.put(nsUri, serialize(reachable));
        }
        return byNsUri;
    }

    /**
     * The metamodel and every package it reaches serialized into a <b>single</b> {@code .ecore} blob (excluding the
     * Ecore datatype library) — the per-project metamodel attachment for Option B(i). Unlike {@link #toEcore} (one blob
     * per package, keyed by nsURI, for a portable bundle), this keeps a multi-package metamodel in one self-consistent
     * resource so {@link #fromEcore} reads it back whole. Copies are serialized so the live packages are never detached.
     */
    public static byte[] toEcoreBundle(EPackage metamodel) {
        List<EPackage> reachable = new ArrayList<>();
        for (EPackage p : EmfTypes.reachable(metamodel)) {
            if (p.getNsURI() != null && !EcorePackageNsUri.ECORE.equals(p.getNsURI())) {
                reachable.add(p);
            }
        }
        ResourceSet resourceSet = MAPPER.newResourceSet();
        Resource resource = resourceSet.createResource(URI.createURI("metamodel.ecore"));
        resource.getContents().addAll(EcoreUtil.copyAll(reachable)); // copyAll preserves cross-package references
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            resource.save(out, Map.of());
        } catch (IOException impossible) {
            throw new UncheckedIOException("serializing an .ecore metamodel bundle to memory should not fail", impossible);
        }
        return out.toByteArray();
    }

    /** Loads the {@link EPackage}s in an {@code .ecore} blob (as produced by {@link #serialize} or {@link #toEcoreBundle}). */
    public static List<EPackage> fromEcore(byte[] ecore) {
        ResourceSet resourceSet = MAPPER.newResourceSet();
        Resource resource = resourceSet.createResource(URI.createURI("portable-metamodel.ecore"));
        try {
            resource.load(new ByteArrayInputStream(ecore), Map.of());
        } catch (IOException malformed) {
            throw new IllegalArgumentException("malformed .ecore metamodel", malformed);
        }
        List<EPackage> packages = new ArrayList<>();
        for (EObject root : resource.getContents()) {
            if (root instanceof EPackage ePackage) {
                packages.add(ePackage);
            }
        }
        if (packages.isEmpty()) {
            throw new IllegalArgumentException("no EPackage in the .ecore metamodel");
        }
        return packages;
    }

    /**
     * Registers the metamodels in {@code ecoreByNsUri} into {@code registry}, but only those it cannot already resolve
     * (a client that already has a metamodel keeps its own, richer generated one). Returns the nsURIs newly registered.
     */
    public static Set<String> registerInto(MetamodelRegistry registry, Map<String, byte[]> ecoreByNsUri) {
        Set<String> registered = new LinkedHashSet<>();
        for (Map.Entry<String, byte[]> entry : ecoreByNsUri.entrySet()) {
            if (registry.isRegistered(entry.getKey())) {
                continue;
            }
            for (EPackage metamodel : fromEcore(entry.getValue())) {
                registry.register(metamodel);
            }
            registered.add(entry.getKey());
        }
        return registered;
    }

    /**
     * Registers every {@link EPackage} in a <b>single</b> {@code .ecore} bundle blob (as produced by
     * {@link #toEcoreBundle}) into {@code registry}, skipping any nsURI it can already resolve (a client keeps its own,
     * richer generated metamodel). Returns the nsURIs newly registered. This is the single-blob counterpart to
     * {@link #registerInto(MetamodelRegistry, Map)} — the shared core of the Option&nbsp;B(i) register step, called by
     * both the EMF {@link com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler} and the RCP
     * {@code MetamodelDistribution.Access} so the two never drift.
     */
    public static Set<String> registerBundle(MetamodelRegistry registry, byte[] ecore) {
        Set<String> registered = new LinkedHashSet<>();
        for (EPackage metamodel : fromEcore(ecore)) {
            String nsUri = metamodel.getNsURI();
            if (nsUri != null && !registry.isRegistered(nsUri)) {
                registry.register(metamodel);
                registered.add(nsUri);
            }
        }
        return registered;
    }

    private static byte[] serialize(EPackage metamodel) {
        ResourceSet resourceSet = MAPPER.newResourceSet();
        Resource resource = resourceSet.createResource(URI.createURI(metamodel.getName() + ".ecore"));
        resource.getContents().add(EcoreUtil.copy(metamodel)); // a copy — never detach the live package
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            resource.save(out, Map.of());
        } catch (IOException impossible) {
            throw new UncheckedIOException("serializing an .ecore metamodel to memory should not fail", impossible);
        }
        return out.toByteArray();
    }

    /** The namespace URI of EMF's Ecore metamodel — never bundled, since every client already has it. */
    private static final class EcorePackageNsUri {
        static final String ECORE = org.eclipse.emf.ecore.EcorePackage.eNS_URI;
    }
}
