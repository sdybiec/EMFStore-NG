package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.cli.LocalServer;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateEvent;
import com.humanfactor.emf.repository.clientkit.realtime.RemoteChangeWatch;
import com.humanfactor.emf.repository.clientkit.realtime.SseCommitNotifier;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Option 4 await/callback surface: {@link RemoteChangeWatch} lets a caller await a remote commit without a
 * hand-rolled {@link java.util.concurrent.CountDownLatch}, and is race-free against the change arriving before the
 * await call.
 */
class RemoteChangeWatchTest {

    private static final ModelElementId DOC = ModelElementId.fromString("doc-1");

    private static InMemoryProject seed(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement doc = new InMemoryModelElement(DOC, "Doc");
        doc.setAttribute("title", title);
        p.addElement(doc);
        return p;
    }

    @Test void awaitRemoteChangeReturnsTheAppliedEventWithoutALatch() throws InterruptedException {
        try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
            RepositoryHttpClient ada = server.login("ada", "pw");
            ada.share("proj", seed("v0"), new LogMessage("ada", Instant.now(), "share"));
            RepositoryHttpClient bob = server.login("ada", "pw");

            CheckoutResult co = bob.checkout("proj", Branch.DEFAULT);
            ProjectSpace bobSpace = new ProjectSpace("proj", co.project(), co.version());

            boolean[] callbackFired = {false};
            try (RemoteChangeWatch watch = new RemoteChangeWatch("proj", Branch.DEFAULT,
                    new ControllerSyncGateway(bob, bobSpace), new SseCommitNotifier(bob)).start()) {
                watch.onRemoteChange(event -> callbackFired[0] = true);

                // Ada commits over HTTP; the SSE push drives Bob's auto-update.
                CheckoutResult adaCo = ada.checkout("proj", Branch.DEFAULT);
                ProjectSpace adaSpace = new ProjectSpace("proj", adaCo.project(), adaCo.version());
                ApiChangeRecorder rec = new ApiChangeRecorder();
                rec.install(adaSpace);
                rec.setAttribute(DOC, "title", "live edit");
                new ControllerSyncGateway(ada, adaSpace).commit(new LogMessage("ada", Instant.now(), "live"));

                Optional<AutoUpdateEvent> event = watch.awaitRemoteChange(Duration.ofSeconds(15));
                assertTrue(event.isPresent(), "awaitRemoteChange resolved with the applied remote change");
                assertTrue(event.get().wasApplied());
                assertTrue(callbackFired[0], "the onRemoteChange callback also fired");
                assertEquals("live edit", bobSpace.project().element(DOC).getAttribute("title"));
            }
        }
    }
}
