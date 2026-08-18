package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelDistribution;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import org.eclipse.emf.ecore.EPackage;

/**
 * The EMF-layer implementation of the {@link MetamodelDistribution} seam (Option B(i); drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.8): produces {@code .ecore} content from, and registers it
 * into, the {@link WorkbenchMetamodels workbench metamodel registry}. Bound from {@code MetamodelStartup} so the UI
 * share/checkout flows can attach and fetch a project's metamodel without depending on this bundle.
 */
public final class WorkbenchMetamodelDistribution implements MetamodelDistribution.Access {

    @Override
    public boolean isRegistered(String nsUri) {
        return WorkbenchMetamodels.registry().isRegistered(nsUri);
    }

    @Override
    public byte[] metamodelFor(String nsUri) {
        return WorkbenchMetamodels.registry().resolve(nsUri).map(EmfMetamodels::toEcoreBundle).orElse(null);
    }

    @Override
    public Set<String> register(byte[] ecore) {
        Set<String> registered = new LinkedHashSet<>();
        for (EPackage metamodel : EmfMetamodels.fromEcore(ecore)) {
            String nsUri = metamodel.getNsURI();
            if (nsUri != null && !WorkbenchMetamodels.registry().isRegistered(nsUri)) {
                WorkbenchMetamodels.registry().register(metamodel);
                registered.add(nsUri);
            }
        }
        if (!registered.isEmpty()) {
            persist(ecore); // survive a restart (best-effort)
        }
        return registered;
    }

    private static void persist(byte[] ecore) {
        try {
            Path file = Files.createTempFile("vellum-metamodel", ".ecore");
            Files.write(file, ecore);
            WorkbenchMetamodels.store().register(file);
            Files.deleteIfExists(file);
        } catch (Exception ignored) {
            // registered in-memory this session; persistence is best-effort
        }
    }
}
