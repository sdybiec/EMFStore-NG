package com.humanfactor.emf.repository.launch;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The parent-death backstop that stops an orphaned Local Vellum child (which would otherwise keep the workspace H2
 * database locked) when the workbench that launched it dies abruptly.
 */
class ParentProcessWatchdogTest {

    @Test
    void firesWhenTheParentIsGoneAndOnlyOnce() {
        AtomicBoolean parentAlive = new AtomicBoolean(true);
        AtomicInteger fires = new AtomicInteger();
        ParentProcessWatchdog watchdog =
                new ParentProcessWatchdog(parentAlive::get, Duration.ofMillis(10), fires::incrementAndGet);

        assertFalse(watchdog.checkOnce(), "while the parent is alive the watchdog does not fire");
        assertFalse(watchdog.checkOnce(), "still alive — still no fire");

        parentAlive.set(false);
        assertTrue(watchdog.checkOnce(), "once the parent is gone the watchdog fires");
        assertFalse(watchdog.checkOnce(), "the reaping action is idempotent — it never fires twice");
        org.junit.jupiter.api.Assertions.assertEquals(1, fires.get(), "the exit action ran exactly once");
    }

    @Test
    void theBackgroundPollFiresPromptlyOnceTheParentDies() throws Exception {
        AtomicBoolean parentAlive = new AtomicBoolean(true);
        CountDownLatch fired = new CountDownLatch(1);
        new ParentProcessWatchdog(parentAlive::get, Duration.ofMillis(10), fired::countDown).start();

        // The parent is alive for now: the watchdog must be waiting, not firing.
        assertFalse(fired.await(60, TimeUnit.MILLISECONDS), "the watchdog does not fire while the parent lives");
        parentAlive.set(false);
        assertTrue(fired.await(2, TimeUnit.SECONDS), "the polling thread reaps promptly after the parent dies");
    }

    @Test
    void anUnresolvableParentPidYieldsNoWatchdogSoTheCallerCanExitImmediately() {
        // PID 0 is never a real process handle to watch; forParentPid reports "nothing to watch" (parent already gone).
        Optional<ParentProcessWatchdog> watchdog =
                ParentProcessWatchdog.forParentPid(0L, Duration.ofSeconds(2), () -> { });
        assertTrue(watchdog.isEmpty(), "an unresolvable parent PID produces no watchdog — the caller exits at once");
    }

    @Test
    void aLiveParentPidIsWatchedNotImmediatelyReaped() {
        // Our own PID is certainly alive: the watchdog is created and, checked once, does not fire.
        long selfPid = ProcessHandle.current().pid();
        AtomicInteger fires = new AtomicInteger();
        ParentProcessWatchdog watchdog =
                ParentProcessWatchdog.forParentPid(selfPid, Duration.ofSeconds(2), fires::incrementAndGet).orElseThrow();
        assertFalse(watchdog.checkOnce(), "a live parent is watched, not reaped");
        org.junit.jupiter.api.Assertions.assertEquals(0, fires.get());
    }
}
