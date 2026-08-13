package com.vellum.workbench.ui;

/**
 * A lightweight breadcrumb tracer for pinning down an <em>abrupt</em> workbench termination (a hard/native crash that
 * runs no shutdown hooks and throws no catchable exception, so it leaves an empty {@code .log}). Each call writes one
 * line to stderr (the Eclipse console) and, through {@link System.Logger}, to the platform {@code .log}. When the JVM
 * then dies natively, the <em>last</em> breadcrumb names the subsystem that was executing — which a crash with no Java
 * stack otherwise hides. Purely diagnostic and side-effect-free.
 *
 * <p>Logs via a JDK {@link System.Logger} rather than {@code org.eclipse.core.runtime.ILog}: that package is exported
 * by several modules, so importing it here is rejected as a split package on the JPMS module path (the same reason
 * {@code WorkbenchApplication} logs through {@code System.Logger}). Equinox routes the JDK logger to the platform log.
 */
public final class Diag {

    private static final System.Logger LOG = System.getLogger("com.vellum.workbench.ui.Diag");

    private Diag() {
    }

    public static void trace(String message) {
        // stderr first and unconditionally — it reaches the Eclipse console even if the platform log is unavailable.
        System.err.println("[vellum] " + message);
        try {
            LOG.log(System.Logger.Level.INFO, message);
        } catch (RuntimeException loggingFailed) {
            // a breadcrumb must never throw
        }
    }
}
