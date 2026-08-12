package com.humanfactor.emf.repository.it.example;

/**
 * A trivial long-lived child process for {@link OrphanReapOverProcessTest}: it blocks forever so the test has a real
 * OS process to record, check liveness on, and reap via {@code ProcessHandle}. Launched as a separate JVM.
 */
public final class SleeperMain {

    private SleeperMain() {
    }

    public static void main(String[] args) throws InterruptedException {
        Thread.currentThread().join(); // stay alive until the test destroys the process
    }
}
