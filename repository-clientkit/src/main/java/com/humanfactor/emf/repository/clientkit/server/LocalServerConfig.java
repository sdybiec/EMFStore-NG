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

    /** Sensible defaults for the trial: up to 30 polls, 500 ms apart (~15 s to become ready). */
    public static LocalServerConfig defaults(String serverId) {
        return new LocalServerConfig(serverId, 30, Duration.ofMillis(500));
    }
}
