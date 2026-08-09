package com.humanfactor.emf.repository.api.admin;

/**
 * One readiness probe's outcome (production-readiness PROD-04): which dependency, healthy or not, and a short
 * human detail. Part of the client↔server contract — reconstructed from a {@code /readyz} response — so it
 * lives in {@code api.admin}, not nested in the server-side {@code HealthProbe} SPI that produces it.
 */
public record ProbeResult(String name, boolean healthy, String detail) {

    public static ProbeResult ok(String name) {
        return new ProbeResult(name, true, "ok");
    }

    public static ProbeResult fail(String name, String detail) {
        return new ProbeResult(name, false, detail);
    }
}
