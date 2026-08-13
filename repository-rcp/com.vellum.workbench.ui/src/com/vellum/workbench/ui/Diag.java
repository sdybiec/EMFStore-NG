package com.vellum.workbench.ui;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * A lightweight breadcrumb tracer for pinning down an <em>abrupt</em> workbench termination (a hard/native crash that
 * runs no shutdown hooks and throws no catchable exception, so it leaves an empty {@code .log}). Each call writes one
 * flushed line to the platform {@code .log} (INFO) and to stderr (the Eclipse console). When the JVM then dies
 * natively, the <em>last</em> breadcrumb names the subsystem that was executing — which a crash with no Java stack
 * otherwise hides. Purely diagnostic and side-effect-free; safe to leave in place.
 */
public final class Diag {

    private Diag() {
    }

    public static void trace(String message) {
        System.err.println("[vellum] " + message);
        Bundle bundle = FrameworkUtil.getBundle(Diag.class);
        if (bundle != null) {
            Platform.getLog(bundle).log(new Status(IStatus.INFO, bundle.getSymbolicName(), message));
        }
    }
}
