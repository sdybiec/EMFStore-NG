package com.humanfactor.emf.repository.clientkit.server;

/**
 * Pauses between readiness attempts. Injected so tests drive the controller with a no-op sleeper (no wall-clock
 * waits); the default delegates to {@link Thread#sleep(long)} and restores the interrupt flag.
 */
@FunctionalInterface
public interface Sleeper {

    void sleep(long millis);

    static Sleeper threadSleep() {
        return millis -> {
            if (millis <= 0) {
                return;
            }
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
    }
}
