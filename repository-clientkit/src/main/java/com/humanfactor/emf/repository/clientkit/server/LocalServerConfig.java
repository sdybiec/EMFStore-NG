package com.humanfactor.emf.repository.clientkit.server;

import java.time.Duration;
import java.util.Objects;

/**
 * What the workbench asks of the bundled Local Vellum (drill-down {@code vellum-rcp-local-server-and-acl.md},
 * Part A). {@code serverId} names the resulting server node; the readiness budget bounds how long the controller
 * polls before declaring the launch failed.
 *
 * @param serverId              stable id for the local server node in the workspace registry
 * @param maxReadinessAttempts  number of {@code /readyz} polls before giving up (must be ≥ 1)
 * @param pollInterval          delay between readiness polls
 */
public record LocalServerConfig(String serverId, int maxReadinessAttempts, Duration pollInterval) {

    public LocalServerConfig {
        Objects.requireNonNull(serverId, "serverId");
        Objects.requireNonNull(pollInterval, "pollInterval");
        if (maxReadinessAttempts < 1) {
            throw new IllegalArgumentException("maxReadinessAttempts must be >= 1: " + maxReadinessAttempts);
        }
        if (pollInterval.isNegative()) {
            throw new IllegalArgumentException("pollInterval must not be negative: " + pollInterval);
        }
    }

    /**
     * Defaults for the trial: up to 90 polls, 500 ms apart — a 45-second ceiling, raised from 15.
     *
     * <h2>Why the ceiling is generous</h2>
     * This is what {@code StartLocalServerHandler} uses, so it governs a real person's first launch of Local
     * Vellum — a cold JVM start, an H2 database being created for the first time, and on Windows an antivirus
     * scanner reading every file the child writes. All of those are first-run costs that a warm developer
     * machine does not pay, and 15 seconds left very little room for them.
     *
     * <p>The asymmetry is what settles the number. The controller returns the moment {@code /readyz} answers, so
     * a healthy launch is unaffected by this value — it costs a couple of seconds whatever the ceiling is. The
     * only thing a bigger ceiling buys is a longer wait before a genuinely broken launch is reported, against a
     * smaller one's risk of calling a slow launch a failed one. Getting that wrong in the tight direction means
     * the trial appears broken on the machine most likely to be slow, on the first run, which is the worst
     * moment this product has to be wrong in.
     */
    public static LocalServerConfig defaults(String serverId) {
        return new LocalServerConfig(serverId, 90, Duration.ofMillis(500));
    }
}
