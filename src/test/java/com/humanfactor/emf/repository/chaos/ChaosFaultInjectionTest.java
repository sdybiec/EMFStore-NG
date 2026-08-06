package com.humanfactor.emf.repository.chaos;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.resilience.CircuitBreaker;
import com.humanfactor.emf.repository.resilience.Retry;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceException;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Chaos / fault-injection (production-readiness PROD-15): with a {@link FaultInjectingPersistenceProvider}
 * simulating a flaky datastore, a failed commit leaves <b>no partial state</b>, a read failure is surfaced
 * cleanly, and the PROD-12 {@link Retry} / {@link CircuitBreaker} recover a transient blip.
 */
class ChaosFaultInjectionTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage retitle(String from, String to) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", from, to)), log);
    }

    @Test
    void aFailedCommitLeavesNoPartialState() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        FaultInjectingPersistenceProvider flaky = new FaultInjectingPersistenceProvider(store);
        RepositoryService svc = new RepositoryService(flaky);
        VersionId base = svc.share("lib", bookProject(), log).id();

        // The append fails. The commit must throw and NOT advance the branch head.
        flaky.failNextWrites(1);
        assertThrows(PersistenceException.class,
                () -> svc.commit("lib", Branch.DEFAULT, base, retitle(null, "EMF"), log));

        assertEquals(base, svc.headOf("lib", Branch.DEFAULT), "head must not have moved on a failed commit");
        assertEquals(1, svc.getHistory("lib", Branch.DEFAULT).size()); // only v0
    }

    @Test
    void aReadFailureIsSurfacedNotCorrupting() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        FaultInjectingPersistenceProvider flaky = new FaultInjectingPersistenceProvider(store);
        RepositoryService svc = new RepositoryService(flaky);
        svc.share("lib", bookProject(), log);

        flaky.failNextReads(1);
        assertThrows(PersistenceException.class, () -> svc.checkout("lib", Branch.DEFAULT));

        // Recovers on the next attempt — the store was never corrupted.
        assertEquals("Book", svc.checkout("lib", Branch.DEFAULT).project().element(book).type());
    }

    @Test
    void retryRecoversaTransientDatastoreBlip() throws Exception {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        FaultInjectingPersistenceProvider flaky = new FaultInjectingPersistenceProvider(store);
        RepositoryService svc = new RepositoryService(flaky);
        VersionId base = svc.share("lib", bookProject(), log).id();

        // Two transient failures, then success — wrapped in a Retry (1ms backoff keeps the test quick).
        flaky.failNextWrites(2);
        Retry retry = new Retry(5, 1, 1, e -> e instanceof PersistenceException);
        Version v = retry.call(() -> svc.commit("lib", Branch.DEFAULT, base, retitle(null, "EMF"), log));

        assertEquals(v.id(), svc.headOf("lib", Branch.DEFAULT));
    }

    @Test
    void aBreakerTripsUnderSustainedDatastoreFailure() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        FaultInjectingPersistenceProvider flaky = new FaultInjectingPersistenceProvider(store);
        RepositoryService svc = new RepositoryService(flaky);
        VersionId base = svc.share("lib", bookProject(), log).id();

        CircuitBreaker breaker = new CircuitBreaker("db", 3, 10_000);
        flaky.failNextWrites(100); // datastore is down hard

        for (int i = 0; i < 3; i++) {
            assertThrows(PersistenceException.class,
                    () -> breaker.call(() -> svc.commit("lib", Branch.DEFAULT, base, retitle(null, "x"), log)));
        }
        assertEquals(CircuitBreaker.State.OPEN, breaker.state()); // now fails fast, sparing the sick store
    }
}
