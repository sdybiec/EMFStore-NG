package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelStore;
import java.nio.file.Path;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.FrameworkUtil;

/**
 * The workbench-wide {@link MetamodelRegistry} (M2; drill-down {@code vellum-rcp-emf-onboarding.md} §2): the single
 * registry the reflective editor resolves metamodels through and the Register-Metamodel action loads {@code .ecore}
 * files into. Generated metamodels resolve through its global-registry fallback for free; dynamic {@code .ecore}
 * metamodels become resolvable once registered here.
 *
 * <p>Dynamic registrations are remembered across sessions through the {@link #store()}: the Register action records
 * each loaded {@code .ecore}, and the start-up registrar re-loads them (alongside the bundled samples) so the same
 * metamodels are available next launch without re-registering. The store lives in the plugin state location.
 */
public final class WorkbenchMetamodels {

    private static final MetamodelRegistry REGISTRY = new MetamodelRegistry();
    private static final String STORE_DIR = "metamodels";

    private static MetamodelStore store;

    private WorkbenchMetamodels() {
    }

    public static MetamodelRegistry registry() {
        return REGISTRY;
    }

    /**
     * The cross-session store of user-registered {@code .ecore} metamodels: a directory under the plugin state
     * location into which {@link MetamodelStore#register} copies each registered metamodel, so it survives the
     * original file moving or being deleted.
     */
    public static synchronized MetamodelStore store() {
        if (store == null) {
            Path stateDir = Platform.getStateLocation(FrameworkUtil.getBundle(WorkbenchMetamodels.class))
                    .toFile().toPath();
            store = new MetamodelStore(stateDir.resolve(STORE_DIR));
        }
        return store;
    }
}
