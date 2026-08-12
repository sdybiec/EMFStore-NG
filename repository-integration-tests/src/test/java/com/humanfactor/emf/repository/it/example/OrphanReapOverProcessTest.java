package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.clientkit.server.LocalServerRecord;
import com.humanfactor.emf.repository.clientkit.server.LocalServerRegistry;
import com.humanfactor.emf.repository.clientkit.server.OrphanPolicy;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the orphan-reaping mechanics (drill-down {@code vellum-rcp-local-server-and-acl.md} §A.10) over a real OS
 * process, using the kit's {@link LocalServerRegistry} + {@link OrphanPolicy} and a live {@link ProcessHandle}: a
 * confirmed live orphan is reaped and its record cleared; a record whose pid is dead is stale — deleted without
 * killing anything. (The app-layer {@code LocalServerReaper} wires these together with real identity oracles; it is
 * verified by construction, as the RCP bundles are not part of the Maven reactor.)
 */
class OrphanReapOverProcessTest {

    @TempDir
    Path dir;

    private Process launchSleeper() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = Path.of(
                SleeperMain.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        return new ProcessBuilder(java, "-cp", classpath, SleeperMain.class.getName())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    private LocalServerRegistry registryFor(long pid, boolean persistent) {
        LocalServerRegistry registry = new LocalServerRegistry(dir.resolve("vellum-local-server.pid"));
        registry.write(new LocalServerRecord(pid, 1, 2, URI.create("http://localhost:1"), "tok",
                System.currentTimeMillis(), persistent));
        return registry;
    }

    @Test
    void confirmedLiveOrphanIsReapedAndRecordCleared() throws Exception {
        Process child = launchSleeper();
        try {
            LocalServerRegistry registry = registryFor(child.pid(), false);

            boolean pidAlive = ProcessHandle.of(child.pid()).map(ProcessHandle::isAlive).orElse(false);
            assertTrue(pidAlive, "the recorded process is alive");
            // Identity is true here because the test owns the process; the policy then reaps an ephemeral orphan.
            assertEquals(OrphanPolicy.Action.REAP,
                    OrphanPolicy.decide(registry.read().orElseThrow(), pidAlive, true));

            ProcessHandle.of(child.pid()).ifPresent(handle -> {
                handle.destroy();
                try {
                    handle.onExit().get(5, TimeUnit.SECONDS);
                } catch (Exception stuck) {
                    handle.destroyForcibly();
                }
            });
            registry.delete();

            assertTrue(child.waitFor(5, TimeUnit.SECONDS), "the orphan process exited");
            assertFalse(child.isAlive());
            assertTrue(registry.read().isEmpty(), "the run-record was cleared");
        } finally {
            child.destroyForcibly();
        }
    }

    @Test
    void deadPidRecordIsStaleAndClearedWithoutKilling() throws Exception {
        Process child = launchSleeper();
        long pid = child.pid();
        child.destroyForcibly();
        assertTrue(child.waitFor(5, TimeUnit.SECONDS), "the process exited (its pid is now dead)");

        LocalServerRegistry registry = registryFor(pid, false);
        boolean pidAlive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
        assertFalse(pidAlive, "the recorded pid is no longer alive");
        assertEquals(OrphanPolicy.Action.STALE,
                OrphanPolicy.decide(registry.read().orElseThrow(), pidAlive, false));

        registry.delete(); // STALE deletes the record; no process to kill
        assertTrue(registry.read().isEmpty(), "the stale record was cleared");
    }
}
