package com.humanfactor.emf.repository.sample.extlibrary.goldenpaths;

/**
 * A trivial child-JVM entry point for scene 23 (local-server adopt/reaper/orphan recovery): it stands in for an
 * orphaned embedded Vellum server process — a real OS process with a real pid that the tour reaps. It simply stays
 * alive until it is killed, with a two-minute self-terminating backstop so a failed reap never leaks a process.
 */
public final class OrphanSleeperMain {

    private OrphanSleeperMain() {
    }

    public static void main(String[] args) {
        try {
            Thread.sleep(java.time.Duration.ofMinutes(2).toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
