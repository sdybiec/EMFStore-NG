package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.MetamodelManager;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelStore;
import java.nio.file.Path;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.FrameworkUtil;

/**
 * The workbench-wide {@link MetamodelManager} (M2; drill-down {@code vellum-rcp-emf-onboarding.md} §2): the single
 * registry the reflective editor resolves metamodels through and the Register-Metamodel action loads {@code .ecore}
 * files into, plus the cross-session store that remembers dynamic registrations across launches.
 *
 * <p>A thin workbench binding over the headless kit {@link MetamodelManager} (ADR 0011 phase 2, §4.3): all this adds
 * is the OSGi state location as the store directory. The registry/store logic lives in the kit, so a headless EMF
 * consumer manages metamodels the same way without the workbench.
 */
public final class WorkbenchMetamodels {

    private static final String STORE_DIR = "metamodels";

    private static MetamodelManager manager;

    private WorkbenchMetamodels() {
    }

    /** The workbench's metamodel manager, rooted at this bundle's OSGi state location. */
    public static synchronized MetamodelManager manager() {
        if (manager == null) {
            Path stateDir = Platform.getStateLocation(FrameworkUtil.getBundle(WorkbenchMetamodels.class))
                    .toFile().toPath();
            manager = new MetamodelManager(stateDir.resolve(STORE_DIR));
        }
        return manager;
    }

    public static MetamodelRegistry registry() {
        return manager().registry();
    }

    /**
     * The cross-session store of user-registered {@code .ecore} metamodels: a directory under the plugin state
     * location into which {@link MetamodelStore#register} copies each registered metamodel, so it survives the
     * original file moving or being deleted.
     */
    public static MetamodelStore store() {
        return manager().store();
    }
}
