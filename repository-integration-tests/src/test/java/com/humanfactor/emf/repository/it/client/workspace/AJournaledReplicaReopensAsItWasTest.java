package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.workspace.FilesystemWorkspaceStore;
import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A replica whose base is kept as a checkpoint and a journal of deltas reopens exactly as it was, after every sync.
 *
 * <h2>Why this is the test the journal stands on</h2>
 * The journal does not copy the base; it records what moved it — the batch a commit sent, the span an update applied —
 * and a reopen rebuilds the base by replaying those onto the checkpoint. That is only right if the recorded delta is
 * exactly what took the live base where it went, on every path: a commit, a fast-forward update, an update merged under
 * pending edits, a conflict resolved for the local side. A delta that is wrong by one operation rebuilds a base that is
 * wrong by one operation, and nothing else would say so until the replica diverged.
 *
 * <p>So the property is checked directly rather than reasoned: one replica, durable through the filesystem store,
 * against a second user making competing edits on the same elements, with the replica <b>closed and reopened from disk
 * after every action</b> and required to come back equal to what it was — the same base version, the same pending
 * operations, and the same project by value. It then carries on from the reopened copy, so every later delta is
 * chained onto a base the journal rebuilt. One seed runs with every open compacting, so checkpoints written from a
 * replayed base are exercised too.
 */
class AJournaledReplicaReopensAsItWasTest {

    private static final String PROJECT = "journal";
    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final int ELEMENTS = 6;

    @TempDir Path root;

    @AfterEach
    void clearProperties() {
        System.clearProperty("vellum.snapshotJournal.compactEntries");
        System.clearProperty("vellum.snapshotJournal.compactBytes");
    }

    @Test
    void reopensAsItWasAfterEverySync() throws Exception {
        for (long seed = 1; seed <= 6; seed++) {
            run(seed, 50);
        }
    }

    /**
     * On a model this small one entry is past the byte bound, so the run above compacts at most opens and replays a
     * chain of one. Here nothing compacts: every reopen replays the whole chain since the checkout, which is the case
     * that grows in use.
     */
    @Test
    void reopensAsItWasWhenNothingCompacts() throws Exception {
        System.setProperty("vellum.snapshotJournal.compactBytes", Long.toString(Long.MAX_VALUE));
        System.setProperty("vellum.snapshotJournal.compactEntries", Integer.toString(Integer.MAX_VALUE));
        for (long seed = 201; seed <= 204; seed++) {
            int longest = run(seed, 60);
            assertTrue(longest >= 10, "seed " + seed + " never built a chain longer than " + longest + " entries");
        }
    }

    @Test
    void reopensAsItWasWhenEveryOpenCompacts() throws Exception {
        System.setProperty("vellum.snapshotJournal.compactEntries", "0");
        for (long seed = 101; seed <= 103; seed++) {
            run(seed, 40);
        }
    }

    /** One user's replica: a space, a recorder over it, a controller for it. */
    private static final class Replica {
        ProjectSpace space;
        final ApiChangeRecorder recorder = new ApiChangeRecorder();
        SynchronizationController controller;
        final String tag;
        int created;

        Replica(String tag, ProjectSpace space, ServerConnection connection) {
            this.tag = tag;
            adopt(space, connection);
        }

        void adopt(ProjectSpace next, ServerConnection connection) {
            if (space != null) {
                recorder.uninstall();
            }
            space = next;
            recorder.install(() -> space);
            controller = new SynchronizationController(connection.endpoint(), space);
        }
    }

    /** Runs one seed; returns the longest journal chain any reopen replayed. */
    private int run(long seed, int rounds) throws Exception {
        Random rnd = new Random(seed);
        ServerConnection connection = InProcessServerConnection.of(
                new com.humanfactor.emf.repository.server.RepositoryService(
                        new com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider()));
        connection.share(PROJECT, seedProject(), LOG);

        Path dir = Files.createDirectories(root.resolve("seed" + seed));
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(dir);
        CheckoutResult checkout = connection.checkout(PROJECT);
        String slot = store.projectSlot(PROJECT, "a");
        ProjectSpaceHandle handle = new ProjectSpaceHandle(PROJECT, "a", new ServerRef("s"), checkout.version(), slot);
        ProjectSpace durable = new ProjectSpace(PROJECT, checkout.project(), checkout.version());
        store.enableDurability(durable, handle);
        store.writeSnapshot(slot, checkout.project().copy(), checkout.version());
        Replica a = new Replica("a", durable, connection);

        CheckoutResult other = connection.checkout(PROJECT);
        Replica b = new Replica("b", new ProjectSpace(PROJECT, other.project(), other.version()), connection);

        int journaled = 0;
        int longest = 0;
        for (int round = 0; round < rounds; round++) {
            int action = rnd.nextInt(5);
            String what;
            switch (action) {
                case 0 -> {
                    edit(a, rnd);
                    what = "edit";
                }
                case 1 -> {
                    sync(a);
                    what = "commit";
                }
                case 2 -> {
                    // Both overloads, because they reach the base by different code: update() fast-forwards or merges
                    // under its gate, update(policy) merges under the policy. Each passes the delta its own way, and
                    // a test of one says nothing about the other — which a falsification of update()'s delta showed.
                    if (rnd.nextBoolean()) {
                        a.controller.update(new PreferLocalPolicy());
                        what = "update(policy)";
                    } else {
                        a.controller.update();
                        what = "update()";
                    }
                }
                default -> {
                    edit(b, rnd);
                    sync(b);
                    what = "the other user's commit";
                }
            }
            int entries = journalEntries(Path.of(slot));
            longest = Math.max(longest, entries);
            if (entries > 0) {
                journaled++;
            }
            reopenAndCompare(store, handle, a, connection, "seed " + seed + ", round " + round + ", after " + what);
        }
        sync(a);
        a.controller.update(new PreferLocalPolicy());
        reopenAndCompare(store, handle, a, connection, "seed " + seed + ", at the end");
        assertTrue(journaled > 0 || System.getProperty("vellum.snapshotJournal.compactEntries") != null,
                "seed " + seed + " never journaled a move, so it tested nothing about the journal");
        a.space.close();
        return longest;
    }

    /** How many entries the journal holds: its framed records, counted by their length prefixes. */
    private static int journalEntries(Path dir) throws java.io.IOException {
        Path file = dir.resolve("state.journal");
        if (!Files.exists(file)) {
            return 0;
        }
        java.nio.ByteBuffer bytes = java.nio.ByteBuffer.wrap(Files.readAllBytes(file));
        int n = 0;
        for (int pos = 0; pos + 8 <= bytes.limit(); pos += 8 + bytes.getInt(pos)) {
            n++;
        }
        return n;
    }

    /** Closes the replica, reopens it from disk, and requires it back as it was; then carries on from the reopened copy. */
    private static void reopenAndCompare(FilesystemWorkspaceStore store, ProjectSpaceHandle handle, Replica a,
                                         ServerConnection connection, String where) {
        Project project = a.space.project().copy();
        VersionId base = a.space.baseVersion();
        List<AbstractOperation> pending = List.copyOf(a.space.pendingOperations());
        a.space.close();
        ProjectSpace reopened = store.open(handle);
        assertEquals(base, reopened.baseVersion(), where + ": base version");
        assertEquals(pending, reopened.pendingOperations(), where + ": pending operations");
        assertEquals(project, reopened.project(), where + ": the reopened project is not the one that was closed — "
                + "the journal rebuilt a different base");
        a.adopt(reopened, connection);
    }

    /** Commits, updating under the local policy and retrying while the other user's commit is in the way. */
    private static void sync(Replica r) {
        // RETRY-POLICY: none in the timed sense. The two users take turns on this one thread, so head cannot move
        // while this runs: a stale-base refusal is answered by one update and the retry lands. The cap is a stuck
        // detector, and exhausting it fails the test.
        for (int attempt = 0; attempt < 4; attempt++) {
            CommitResult result = r.controller.commit(LOG);
            if (result.status() == CommitResult.Status.COMMITTED
                    || result.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                return;
            }
            r.controller.update(new PreferLocalPolicy());
        }
        throw new AssertionError(r.tag + " could not commit");
    }

    /** One to three edits through the recorder: titles, references, creates and deletes, on shared elements. */
    private static void edit(Replica r, Random rnd) {
        Project p = r.space.project();
        int n = 1 + rnd.nextInt(3);
        for (int i = 0; i < n; i++) {
            List<ModelElementId> ids = new ArrayList<>();
            p.elementIds().forEach(ids::add);
            ModelElementId target = ids.get(rnd.nextInt(ids.size()));
            switch (rnd.nextInt(5)) {
                case 0, 1 -> r.recorder.setAttribute(target, "title", r.tag + "-" + rnd.nextInt(1000));
                case 2 -> {
                    ModelElementId to = ids.get(rnd.nextInt(ids.size()));
                    List<ModelElementId> refs = p.element(target).references("refs");
                    if (!refs.contains(to)) {
                        r.recorder.addToReference(target, "refs", refs.size(), List.of(to));
                    }
                }
                case 3 -> {
                    List<ModelElementId> refs = p.element(target).references("refs");
                    if (!refs.isEmpty()) {
                        r.recorder.removeFromReference(target, "refs", refs.get(rnd.nextInt(refs.size())));
                    }
                }
                default -> {
                    ModelElementId own = ModelElementId.fromString("gen-" + r.tag + "-" + r.created);
                    if (r.created > 0 && rnd.nextBoolean()) {
                        ModelElementId victim = ModelElementId.fromString("gen-" + r.tag + "-" + rnd.nextInt(r.created));
                        if (p.element(victim) != null) {
                            r.recorder.delete(victim);
                        }
                    } else {
                        ModelElement made = new InMemoryModelElement(own, "Item");
                        made.setAttribute("title", "made by " + r.tag);
                        r.recorder.create(made);
                        r.created++;
                    }
                }
            }
        }
    }

    private static Project seedProject() {
        InMemoryProject p = new InMemoryProject();
        for (int i = 0; i < ELEMENTS; i++) {
            InMemoryModelElement e = new InMemoryModelElement(ModelElementId.fromString("e" + i), "Item");
            e.setAttribute("title", "e" + i);
            p.addElement(e);
        }
        return p;
    }
}
