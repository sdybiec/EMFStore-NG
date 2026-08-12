package com.humanfactor.emf.repository.clientkit.server;

import java.net.URI;

/**
 * A durable, on-disk record of a launched bundled Local Vellum (drill-down {@code vellum-rcp-local-server-and-acl.md}
 * §A.10): its OS process id, ports, base URI, a per-launch identity {@code token}, when it started, and whether it
 * was launched with durable persistence. Written by the launcher on start and deleted on every clean teardown, so a
 * record still present at the next start-up is the signal of an orphaned server the workbench must reconcile.
 *
 * @param pid                  the child JVM's process id (from {@code Process.pid()})
 * @param repositoryPort       the repository endpoint port
 * @param adminPort            the admin endpoint port
 * @param baseUri              the repository base URI (host + repository port)
 * @param token               a random per-launch id tying this record to that specific child (identity, §A.10.3)
 * @param startedAtEpochMillis wall-clock start time (diagnostics only — reconciliation keys off liveness, not age)
 * @param persistent           whether the server holds durable state (drives reap-vs-adopt, §A.10.4)
 */
public record LocalServerRecord(
        long pid,
        int repositoryPort,
        int adminPort,
        URI baseUri,
        String token,
        long startedAtEpochMillis,
        boolean persistent) {
}
