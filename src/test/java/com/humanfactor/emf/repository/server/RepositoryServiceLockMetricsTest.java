package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.observability.PerformanceMetrics;
import com.humanfactor.emf.repository.server.lock.LockManager;
import com.humanfactor.emf.repository.server.lock.LockManager.LockToken;
import com.humanfactor.emf.repository.server.lock.LockUnavailableException;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** withMetrics() propagates the collector to the LockManager, so sync-lock calls through the service record (spec §13.3). */
class RepositoryServiceLockMetricsTest {

    private RepositoryService service() {
        return new RepositoryService(new InMemoryPersistenceProvider());
    }

    @Test void acquireAndReleaseThroughServiceRecordGrantAndHold() {
        PerformanceMetrics m = new PerformanceMetrics();
        RepositoryService service = service().withMetrics(m);

        LockToken token = service.acquireLock("proj", "alice");
        assertEquals(1, m.lockAcquiresGranted());

        service.releaseLock("proj", token);
        assertEquals(1, m.lockHoldSeconds().count()); // hold time recorded on release
    }

    @Test void rejectedAcquireThroughServiceIsCounted() {
        PerformanceMetrics m = new PerformanceMetrics();
        RepositoryService service = service().withMetrics(m);

        service.acquireLock("proj", "alice");
        assertThrows(LockUnavailableException.class, () -> service.acquireLock("proj", "bob"));

        assertEquals(1, m.lockAcquiresRejected());
        assertTrue(m.lockContentionRatio() > 0);
    }

    @Test void metricsStayWiredWhenLockManagerReplacedAfterwards() {
        // Order-independence: withMetrics() then withLockManager() must still record on the new manager.
        PerformanceMetrics m = new PerformanceMetrics();
        RepositoryService service = service().withMetrics(m).withLockManager(new LockManager());

        service.acquireLock("proj", "alice");
        assertEquals(1, m.lockAcquiresGranted());
    }
}
