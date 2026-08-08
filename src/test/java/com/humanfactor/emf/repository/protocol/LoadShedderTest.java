package com.humanfactor.emf.repository.protocol;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for {@link LoadShedder} (production-readiness PROD-14): admits up to the cap, sheds beyond it,
 * frees capacity on release, and tracks the in-flight / saturation / shed autoscaling signals.
 */
class LoadShedderTest {

    @Test
    void admitsUpToTheCapThenSheds() {
        LoadShedder shedder = new LoadShedder(2);
        assertTrue(shedder.tryAcquire());
        assertTrue(shedder.tryAcquire());
        assertFalse(shedder.tryAcquire(), "third concurrent request must be shed");

        assertEquals(2, shedder.inFlight());
        assertEquals(2, shedder.admitted());
        assertEquals(1, shedder.shed());
        assertEquals(1.0, shedder.saturation());
    }

    @Test
    void releaseFreesCapacity() {
        LoadShedder shedder = new LoadShedder(1);
        assertTrue(shedder.tryAcquire());
        assertFalse(shedder.tryAcquire());
        shedder.release();
        assertTrue(shedder.tryAcquire(), "capacity freed by release");
        assertEquals(1, shedder.inFlight());
    }

    @Test
    void saturationReflectsInFlightOverCapacity() {
        LoadShedder shedder = new LoadShedder(4);
        shedder.tryAcquire();
        shedder.tryAcquire();
        assertEquals(0.5, shedder.saturation());
    }

    @Test
    void resizeRetunesTheCapLive() {
        LoadShedder shedder = new LoadShedder(1);
        assertTrue(shedder.tryAcquire());
        assertFalse(shedder.tryAcquire(), "at the cap of 1");

        shedder.resize(3); // operator raises the admission cap live
        assertEquals(3, shedder.maxConcurrent());
        assertTrue(shedder.tryAcquire(), "the raised cap admits more at once");
        assertTrue(shedder.tryAcquire());
        assertFalse(shedder.tryAcquire(), "now at the new cap of 3");

        shedder.resize(1); // lower it: in-flight (3) drains naturally, nothing new admitted
        assertFalse(shedder.tryAcquire());
        assertThrows(IllegalArgumentException.class, () -> shedder.resize(0));
    }

    @Test
    void concurrentAcquiresNeverExceedTheCap() throws Exception {
        int cap = 8;
        LoadShedder shedder = new LoadShedder(cap);
        AtomicInteger admitted = new AtomicInteger();
        int threads = 64;
        Thread[] pool = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            pool[i] = new Thread(() -> {
                if (shedder.tryAcquire()) {
                    admitted.incrementAndGet();
                }
            });
        }
        for (Thread t : pool) {
            t.start();
        }
        for (Thread t : pool) {
            t.join();
        }
        // Never over-admitted past the cap, no matter the race.
        assertEquals(cap, admitted.get());
        assertEquals(cap, shedder.inFlight());
        assertEquals(threads - cap, shedder.shed());
    }
}
