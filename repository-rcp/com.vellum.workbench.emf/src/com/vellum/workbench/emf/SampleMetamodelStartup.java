package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
import java.util.Set;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.ui.IStartup;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * Registers the bundled sample metamodels into {@link WorkbenchMetamodels} at workbench start-up, so a project that
 * ships or has already been checked out against a sample (e.g. the Gutenberg Library) is browsable and openable
 * without first loading the sample or hand-registering its {@code .ecore} — Open Model finds the metamodel the model
 * records (drill-down {@code vellum-rcp-emf-onboarding.md} §2, §6).
 *
 * <p>Runs via {@code org.eclipse.ui.startup}, i.e. on a background thread after the workbench is up: the
 * {@code .ecore} load is off the UI thread, and {@link WorkbenchMetamodels#registry()} is thread-safe. Best-effort —
 * a failure is logged and never blocks start-up; a user can still register metamodels by hand.
 */
public final class SampleMetamodelStartup implements IStartup {

    @Override
    public void earlyStartup() {
        try {
            Set<String> registered = new SampleLibrary().register(WorkbenchMetamodels.registry());
            log(IStatus.INFO, "Registered bundled sample metamodels: " + String.join(", ", registered));
        } catch (RuntimeException failed) {
            log(IStatus.WARNING, "Could not register the bundled sample metamodels: " + failed.getMessage());
        }
    }

    private static void log(int severity, String message) {
        Bundle bundle = FrameworkUtil.getBundle(SampleMetamodelStartup.class);
        if (bundle != null) {
            Platform.getLog(bundle).log(new Status(severity, bundle.getSymbolicName(), message));
        }
    }
}
