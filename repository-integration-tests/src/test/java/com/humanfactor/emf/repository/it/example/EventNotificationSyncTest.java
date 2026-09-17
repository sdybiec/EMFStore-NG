package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's update-notification story (spec §14.5): the server pushes a best-effort {@link VersionEvent}
 * to subscribers when a project advances, so a client can react — pull with {@code update} — instead of
 * polling on a timer (the push complement to the phase-2 poller). Notifications are hints; the authoritative
 * state still comes from {@code update}.
 *
 * <p>A {@link RepositoryService#withNotifications} wiring publishes on each commit; delivery is best-effort
 * (a throwing subscriber doesn't block others) and scoped per project. The reactive case shows a subscriber
 * calling {@code update()} the moment it's told a new version landed, converging without a poll loop.
 */
class EventNotificationSyncTest {

    private static final String PROJECT = "gutenberg";
    private final ModelElementId book = ModelElementId.fromString("b0");

    private InMemoryNotificationTransport events;
    private RepositoryService service;
    private VersionId base;

    @BeforeEach
    void shareWithNotifications() {
        events = new InMemoryNotificationTransport();
        service = new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(events);
        base = service.share(PROJECT, library(), log("share the library")).id();
    }

    @Test
    void eachCommitPublishesAVersionEventToSubscribers() {
        List<VersionEvent> received = new CopyOnWriteArrayList<>();
        events.subscribe(PROJECT, received::add);

        Version v1 = service.commit(PROJECT, Branch.DEFAULT, base, retitle("Grimms' Fairy Tales (annotated)"), log("edit 1"));
        Version v2 = service.commit(PROJECT, Branch.DEFAULT, v1.id(), retitle("Grimms' Fairy Tales (2nd ed.)"), log("edit 2"));
        settle(); // fan-out is off the committing thread; this waits on the dispatch rather than sleeping

        assertEquals(2, received.size());
        assertEquals(List.of(v1.id(), v2.id()), received.stream().map(VersionEvent::version).toList());
        assertEquals(PROJECT, received.get(0).projectId());
        assertEquals(Branch.DEFAULT, received.get(0).branch());
    }

    @Test
    void deliveryIsBestEffortAndScopedToTheProject() {
        events.subscribe(PROJECT, event -> { throw new RuntimeException("subscriber blew up"); }); // must not block others
        List<VersionEvent> healthy = new CopyOnWriteArrayList<>();
        events.subscribe(PROJECT, healthy::add);
        List<VersionEvent> otherProject = new CopyOnWriteArrayList<>();
        events.subscribe("cambium-manual", otherProject::add);

        service.commit(PROJECT, Branch.DEFAULT, base, retitle("Grimms' Fairy Tales (annotated)"), log("edit"));
        settle();

        assertEquals(1, healthy.size());     // the throwing subscriber didn't stop delivery to this one
        assertTrue(otherProject.isEmpty());  // a subscriber to another project hears nothing
    }

    @Test
    void aSubscriberPullsReactivelyWhenNotifiedOfANewVersion() {
        // A client checks the library out and, instead of polling, subscribes: on a version event it updates.
        CheckoutResult checkout = service.checkout(PROJECT);
        ProjectSpace space = new ProjectSpace(PROJECT, checkout.project(), checkout.version());
        SynchronizationController client = new SynchronizationController(service, space);
        events.subscribe(PROJECT, event -> client.update());

        // Its model still shows the original until a peer commits.
        assertEquals("Grimms' Fairy Tales", space.project().element(book).getAttribute("title"));

        // A peer commits; the push fires the client's listener, which pulls the change — no poll loop.
        service.commit(PROJECT, Branch.DEFAULT, base, retitle("Grimms' Fairy Tales (annotated)"), log("peer edit"));
        settle(); // the listener's update() runs on the dispatch thread, so wait for it rather than for a clock
        assertEquals("Grimms' Fairy Tales (annotated)", space.project().element(book).getAttribute("title"));
        space.close();
    }

    /**
     * Waits for every published event to have been fanned out. Version-event dispatch is deliberately <b>off the
     * committing thread</b> — a slow subscriber must not add commit latency — so a test that commits and then
     * asserts on a subscriber has to wait for the dispatch. A bounded wait on the queue draining, never a sleep.
     */
    private void settle() {
        try {
            assertTrue(events.awaitDelivered(java.time.Duration.ofSeconds(10)), "version events must be dispatched");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted waiting for version-event dispatch", e);
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        project.addElement(b0);
        return project;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log("retitle"));
    }

    private LogMessage log(String message) {
        return new LogMessage("alice", Instant.ofEpochSecond(1_700), message);
    }
}
