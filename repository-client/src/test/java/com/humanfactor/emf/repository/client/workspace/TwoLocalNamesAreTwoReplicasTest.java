package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.condition.OS.WINDOWS;

/**
 * Checking out one project twice under two local names must produce two replicas, not two writers on one file.
 *
 * <h2>The report, and why the Windows exception was the lucky half</h2>
 * A {@code mvn clean install} on Windows failed in the Golden Paths tour with
 * {@code AccessDeniedException: ...pending.log.rewriting -> ...pending.log}, thrown from
 * {@code FilePendingLog.rewrite} underneath {@code WorkspaceSdk.checkout}. The tour shares a project as
 * {@code pv-ada} and checks the same project out again as {@code pv-bob} — two users, deliberately.
 *
 * <p>The slot those two landed in was keyed on the <b>project id</b> alone, so both replicas were handed the same
 * directory. Ada's durable space holds {@code pending.log} open; Bob's registration opens a second log on the same
 * file and immediately rewrites it. Windows refuses the rename while Ada's handle is live, and that refusal is the
 * entire reason anybody found out.
 *
 * <p><b>On Linux the same collision is silent and worse.</b> The rename succeeds, Ada's channel goes on writing to
 * an inode with no name, and her pending edits are gone at the next recovery — no exception, no log line, nothing
 * for the tour to notice. The platform that reported a crash was the one that failed safe.
 *
 * <p>So there are two assertions below, and the second is the one that matters. The first is the rule: distinct
 * local names get distinct slots. The second is the consequence, written as data rather than as a path comparison,
 * because a slot rule expressed only as string inequality can be satisfied by a scheme that still loses the edit.
 */
class TwoLocalNamesAreTwoReplicasTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ServerRef ORIGIN = new ServerRef("prod");

    /** One registered replica: the space and the slot it was given. */
    private record Replica(ProjectSpace space, String slot) {
    }

    /**
     * What {@code WorkspaceSdk.register} does for one checkout, with nothing else in the way.
     *
     * <p>The slot comes back with the space because it is <em>allocated</em>, not derived. Asking for it twice is
     * asking for two slots — which this test got wrong first, and the store was right to answer literally.
     */
    private Replica register(FilesystemWorkspaceStore store, String projectId, String localName) {
        String stateKey = store.projectSlot(projectId, localName);
        ProjectSpace space = new ProjectSpace(projectId, new InMemoryProject(), VersionId.of("v1"));
        ProjectSpaceHandle handle =
                new ProjectSpaceHandle(projectId, localName, ORIGIN, VersionId.of("v1"), stateKey);
        store.enableDurability(space, handle);
        store.writeSnapshot(stateKey, new InMemoryProject());
        return new Replica(space, stateKey);
    }

    @Test
    void twoLocalNamesOfOneProjectGetTwoSlots(@TempDir Path root) {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);

        assertNotEquals(store.projectSlot("preview-library", "pv-ada"),
                store.projectSlot("preview-library", "pv-bob"),
                "two local checkouts of one project are two replicas and cannot share a pending log");
    }

    /**
     * The harm, on the platform that does not throw: one replica's pending edit must survive the other's checkout.
     *
     * <p>Written against recovered state rather than against paths. A slot scheme that returned two different
     * strings for the same directory would pass the test above and fail this one, which is the right way round.
     */
    @Test
    @DisabledOnOs(value = WINDOWS, disabledReason =
            "on Windows the collision throws during setUp rather than losing data, which is a different assertion")
    void oneReplicasPendingEditSurvivesTheOthersCheckout(@TempDir Path root) throws Exception {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);

        Replica ada = register(store, "preview-library", "pv-ada");
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(ada.space());
        recorder.create(ModelElement.create(BOOK, "Book"));
        recorder.setAttribute(BOOK, "title", "Foundation (ada)");
        ada.space().flush();

        // Bob checks the same project out. Keyed on the project id, this rewrote the log Ada is holding open.
        Replica bob = register(store, "preview-library", "pv-bob");
        assertNotEquals(ada.slot(), bob.slot(), "the two replicas were given two slots");

        ProjectSpace recovered = ProjectSpace.recover(Path.of(ada.slot()), new InMemoryProject());
        try {
            assertEquals("Foundation (ada)",
                    String.valueOf(((InMemoryProject) recovered.project()).element(BOOK).getAttribute("title")),
                    "Ada's pending edit is still in Ada's log after Bob checked the same project out");
        } finally {
            recovered.close();
            bob.space().close();
            ada.space().close();
        }
    }
}
