package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.workspace.FilesystemWorkspaceStore;
import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.VersionId;

import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A desktop sync cut short after the pending log moved and before the SDK refreshed the base snapshot must reopen as
 * a replica of the server — not as old content under a new version's label.
 *
 * <h2>What happened before</h2>
 * {@code WorkspaceSdk.update} and {@code commit} let the controller move the pending log to the new base version, and
 * only then wrote {@code state.snap} for it ({@code advance}). A power loss between the two left the log naming the
 * new version and the snapshot holding the old one, and nothing compared them. Measured on this setup before the fix:
 * Bob's replica reopened labelled {@code v1} holding {@code v0}'s content, a further update answered
 * {@code UP_TO_DATE}, his next commit landed, and his title read {@code orig} while the server's read {@code alice} —
 * for good. The commit path did the same to a user's <em>own</em> committed edit.
 *
 * <h2>How the cut is made</h2>
 * Not by restoring files afterwards: that builds whatever state the test author believes the cut leaves, and would
 * have passed on the old code too. Bob's replica is assembled from the store and the controller the way
 * {@code WorkspaceSdk.register} assembles it, and the sync is run through the controller — so {@code advance} simply
 * never runs. That is the crash point itself, on any version of the code.
 */
class ASyncCutBeforeTheSnapshotDoesNotDivergeTheReplicaTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");
    private static final String PROJECT = "projA";

    private final RepositoryService server = new RepositoryService(new InMemoryPersistenceProvider());
    private final ServerConnection connection = InProcessServerConnection.of(server);

    private static Project titled(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    private static void edit(ProjectSpace space, String feature, Object from, Object to) {
        AttributeOperation op = new AttributeOperation(BOOK, feature, from, to);
        op.apply(space.project());
        space.record(op);
    }

    private static LogMessage log(String message) {
        return new LogMessage("test", Instant.EPOCH, message);
    }

    /** A durable replica made the way the SDK registers one: durability enabled, the base snapshot written. */
    private ProjectSpaceHandle checkOut(FilesystemWorkspaceStore store, String localName) {
        CheckoutResult checkout = connection.checkout(PROJECT);
        String slot = store.projectSlot(PROJECT, localName);
        ProjectSpaceHandle handle =
                new ProjectSpaceHandle(PROJECT, localName, new ServerRef("s1"), checkout.version(), slot);
        ProjectSpace space = new ProjectSpace(PROJECT, checkout.project(), checkout.version());
        store.enableDurability(space, handle);
        store.writeSnapshot(slot, checkout.project().copy(), checkout.version());
        space.close();
        return handle;
    }

    private Object serverTitle() {
        return connection.checkout(PROJECT).project().element(BOOK).getAttribute("title");
    }

    @Test
    void aMergeCutBeforeTheSnapshotReopensWithTheMergedBase(@TempDir Path root) {
        connection.share(PROJECT, titled("orig"), log("share"));
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        ProjectSpaceHandle bob = checkOut(store, "bob");

        ProjectSpace alice = new ProjectSpace(PROJECT, connection.checkout(PROJECT).project(),
                connection.checkout(PROJECT).version());
        edit(alice, "title", "orig", "alice");
        assertEquals(CommitResult.Status.COMMITTED, new SynchronizationController(connection.endpoint(), alice)
                .commit(log("alice")).status());

        ProjectSpace space = store.open(bob);
        edit(space, "subtitle", null, "bob");
        assertEquals(UpdateResult.Status.MERGED,
                new SynchronizationController(connection.endpoint(), space).update(new PreferLocalPolicy()).status());
        VersionId merged = space.baseVersion();
        space.close(); // the cut: advance() never runs

        ProjectSpace reopened = store.open(bob);
        assertEquals(merged, reopened.baseVersion());
        assertEquals("alice", reopened.project().element(BOOK).getAttribute("title"),
                "the replica reopened at " + merged + " with the content of the version before it; every later "
                        + "update starts from " + merged + ", so alice's change would never arrive");
        assertEquals("bob", reopened.project().element(BOOK).getAttribute("subtitle"));

        assertEquals(CommitResult.Status.COMMITTED, new SynchronizationController(connection.endpoint(), reopened)
                .commit(log("bob")).status());
        assertEquals(serverTitle(), reopened.project().element(BOOK).getAttribute("title"),
                "after the replica's next commit it must agree with the server");
        reopened.close();
    }

    @Test
    void aCommitCutBeforeTheSnapshotReopensWithTheCommittedEdit(@TempDir Path root) {
        connection.share(PROJECT, titled("orig"), log("share"));
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        ProjectSpaceHandle bob = checkOut(store, "bob");

        ProjectSpace space = store.open(bob);
        edit(space, "title", "orig", "bob");
        assertEquals(CommitResult.Status.COMMITTED,
                new SynchronizationController(connection.endpoint(), space).commit(log("bob")).status());
        VersionId committed = space.baseVersion();
        space.close(); // the cut: advance() never runs

        ProjectSpace reopened = store.open(bob);
        assertEquals(committed, reopened.baseVersion());
        assertEquals("bob", reopened.project().element(BOOK).getAttribute("title"),
                "the user's own committed edit vanished locally: the log was trimmed of it and moved to "
                        + committed + ", and the snapshot still held the version before it");
        assertEquals(serverTitle(), reopened.project().element(BOOK).getAttribute("title"));
        reopened.close();
    }
}
