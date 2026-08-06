package com.humanfactor.emf.repository.admin.health;

/**
 * A named <b>readiness</b> check (production-readiness PROD-04): is a dependency this node needs — its
 * store, its keyring/HSM — reachable <i>right now</i>? Probes are registered on {@link NodeHealth} and
 * run on every {@code /readyz} scrape.
 *
 * <p>A probe must be cheap: a rolling deploy polls {@code /readyz} frequently, so a probe should be a
 * single lightweight round trip (a {@code SELECT 1}-class query, a keyring reachability ping), never a
 * heavy scan. The common case is {@link #of(String, Action)} wrapping such a call — healthy iff it
 * completes without throwing.
 */
public interface HealthProbe {

    /** The dependency this probe checks, e.g. {@code "db"} or {@code "keyring"}. */
    String name();

    /** Runs the check now. Must not throw — a failure is reported as an unhealthy {@link Result}. */
    Result check();

    /** One probe's outcome: which dependency, healthy or not, and a short human detail. */
    record Result(String name, boolean healthy, String detail) {
        public static Result ok(String name) {
            return new Result(name, true, "ok");
        }

        public static Result fail(String name, String detail) {
            return new Result(name, false, detail);
        }
    }

    /** A cheap probe action that signals failure by throwing (e.g. a store query, a keyring ping). */
    @FunctionalInterface
    interface Action {
        void run() throws Exception;
    }

    /**
     * Builds a probe from a cheap action — healthy iff it completes without throwing. Example:
     * {@code HealthProbe.of("db", provider::projectIds)} or {@code HealthProbe.of("keyring", keyring::ping)}.
     * Any thrown exception (including its type) becomes the unhealthy detail; the probe never propagates it.
     */
    static HealthProbe of(String name, Action action) {
        return new HealthProbe() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Result check() {
                try {
                    action.run();
                    return Result.ok(name);
                } catch (Exception e) {
                    String msg = e.getMessage() == null ? e.getClass().getSimpleName()
                            : e.getClass().getSimpleName() + ": " + e.getMessage();
                    return Result.fail(name, msg);
                }
            }
        };
    }
}
