package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
import java.util.Set;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.ui.IStartup;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * Populates {@link WorkbenchMetamodels} at workbench start-up so models open without hand-registering their
 * metamodels (drill-down {@code vellum-rcp-emf-onboarding.md} §2, §6):
 *
 * <ul>
 *   <li>restores the dynamic {@code .ecore} metamodels the user registered in previous sessions (from
 *       {@link WorkbenchMetamodels#store()}), and</li>
 *   <li>registers the bundled sample metamodels, so a checked-out sample (e.g. the Gutenberg Library) is browsable
 *       and openable out of the box.</li>
 * </ul>
 *
 * <p>Runs via {@code org.eclipse.ui.startup}, i.e. on a background thread after the workbench is up: the
 * {@code .ecore} loads stay off the UI thread and {@link WorkbenchMetamodels#registry()} is thread-safe. Each step
 * is best-effort — a failure is logged and never blocks start-up; the user can still register metamodels by hand.
 */
public final class MetamodelStartup implements IStartup {

    @Override
    public void earlyStartup() {
        MetamodelRegistry registry = WorkbenchMetamodels.registry();

        try {
            Set<String> restored = WorkbenchMetamodels.store().reload(registry);
            if (!restored.isEmpty()) {
                log(IStatus.INFO, "Restored " + restored.size() + " registered metamodel(s) from a previous session.");
            }
        } catch (RuntimeException failed) {
            log(IStatus.WARNING, "Could not restore previously registered metamodels: " + failed.getMessage());
        }

        try {
            Set<String> registered = new SampleLibrary().register(registry);
            log(IStatus.INFO, "Registered bundled sample metamodels: " + String.join(", ", registered));
        } catch (RuntimeException failed) {
            log(IStatus.WARNING, "Could not register the bundled sample metamodels: " + failed.getMessage());
        }

        try {
            // Let the change tree (Commit/Update/Compare) show each element's metamodel icon via EMF.Edit.
            com.vellum.workbench.ui.changetree.ElementTypeIcons.set(new EmfElementIcons());
        } catch (RuntimeException failed) {
            log(IStatus.WARNING, "Could not install element-type icons: " + failed.getMessage());
        }
    }

    private static void log(int severity, String message) {
        Bundle bundle = FrameworkUtil.getBundle(MetamodelStartup.class);
        if (bundle != null) {
            Platform.getLog(bundle).log(new Status(severity, bundle.getSymbolicName(), message));
        }
    }
}
