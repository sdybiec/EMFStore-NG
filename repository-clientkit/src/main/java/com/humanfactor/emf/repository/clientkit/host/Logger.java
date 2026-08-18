package com.humanfactor.emf.repository.clientkit.host;

/**
 * A minimal logging seam the SDK's managers surface recoverable problems through (ADR&nbsp;0011) without naming a host
 * logging framework. A GUI integrator binds it to its platform log (the RCP workbench binds the OSGi Log Service via
 * {@code PlatformLog}); a headless embedder or test binds {@link #noop()} or its own.
 */
@FunctionalInterface
public interface Logger {

    /** Record a recoverable problem and the throwable that caused it. */
    void warn(String message, Throwable cause);

    /** A logger that discards everything — for an embedder that does not want the manager's diagnostics. */
    static Logger noop() {
        return (message, cause) -> {
        };
    }
}
