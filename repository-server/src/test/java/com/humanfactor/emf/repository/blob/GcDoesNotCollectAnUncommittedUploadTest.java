package com.humanfactor.emf.repository.blob;

import com.humanfactor.emf.repository.api.BlobRef;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.FileNodes;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryReachableBlobs;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A blob that has been uploaded but not yet referenced by a commit must survive a GC pass.
 *
 * <h2>The window, which is not a narrow one</h2>
 * Attaching a file is two round trips. {@code PUT /blob} streams the bytes into the content-addressed store and
 * returns their hash ({@code RepositoryHttpServer.putBlob}); the client then puts that hash on a File node and
 * <em>commits</em>, which is when any version first references it. Between those two the blob exists and nothing
 * points at it.
 *
 * <p>{@link RepositoryReachableBlobs} builds the keep-set by walking committed versions — every branch, every
 * retained version, which is exactly right for history retention and says nothing about uploads in flight. So a
 * GC pass in that window computes a keep-set that legitimately excludes the new blob, and
 * {@link BlobStore#gc} deletes it. The commit that follows then succeeds, because nothing checks, and the
 * repository has a version whose File node names a blob that is gone.
 *
 * <p>This is not a race in the usual millisecond sense. The interval is however long the client takes between
 * uploading and committing — a large attachment over a slow link, a user who attaches a file and keeps editing,
 * an offline client that uploads on reconnect and commits after a merge. It is minutes, not microseconds, and on
 * an always-on server there is no quiescent moment for an operator to schedule a collection into.
 *
 * <h2>Why the test needs no threads</h2>
 * The interleaving that matters is an ordering, not a timing: keep-set computed, blob uploaded, sweep, commit.
 * Written with threads it would be a flaky test of the same fact. Written as a sequence it is deterministic and
 * says exactly which order breaks.
 */
class GcDoesNotCollectAnUncommittedUploadTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "attach");
    private static final ModelElementId FILE = ModelElementId.fromString("f0");

    private static InMemoryProject projectWithFile(String blobHash) {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement file = new InMemoryModelElement(FILE, FileNodes.TYPE);
        file.setAttribute(FileNodes.BLOB_HASH, blobHash);
        project.addElement(file);
        return project;
    }

    /**
     * Anti-vacuity: the grace protects a <em>recent</em> upload, it does not stop collection.
     *
     * <p>A store that simply never collected would satisfy the test above, and would be a disk leak rather than a
     * fix. With the window closed, an unreferenced blob goes as it always did.
     */
    @Test
    void anUnreferencedBlobIsStillCollectedOnceItIsPastTheGrace() {
        InMemoryBlobStore store = new InMemoryBlobStore();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("P", projectWithFile("seed"), LOG);
        BlobRef orphan = store.put("nothing will ever reference this".getBytes());

        int collected = new BlobGarbageCollector(store, new RepositoryReachableBlobs(service), Duration.ZERO)
                .collect();

        assertEquals(1, collected, "past the grace, an unreferenced blob is collected exactly as before");
        assertFalse(store.contains(orphan), "and it is gone");
    }

    /**
     * Re-uploading identical content restarts the clock, because a deduplicating upload is still an upload.
     *
     * <h2>Why this is not an edge case</h2>
     * The store is content-addressed, so a second client sending the same bytes gets the same hash and no new
     * file. That client is about to commit a reference to it exactly like the first one — but without a refresh
     * the blob's age is the <em>original</em> arrival, which may already be past the grace. The protection would
     * then be absent for precisely the upload that is in flight.
     *
     * <p>Tested on the filesystem store by ageing the file's timestamp rather than by injecting a clock: the
     * production store's age <em>is</em> the mtime, so setting it back is the same fact a slow day would produce,
     * and it keeps a clock seam out of the store for one test's benefit.
     */
    @Test
    void reuploadingIdenticalContentRestartsTheGraceClock(@TempDir Path dir) throws Exception {
        FilesystemBlobStore store = new FilesystemBlobStore(dir);
        byte[] content = "an attachment two clients both have".getBytes();
        BlobRef ref = store.put(content);

        // Age it well past any grace, as if the first upload were days ago and never committed.
        Path file = Files.walk(dir).filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().equals(ref.hash()))
                .findFirst().orElseThrow(() -> new AssertionError("the blob file is not where gc looks for it"));
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(Duration.ofDays(7))));

        store.put(content); // the second client's upload: deduplicates, and must restart the clock

        assertEquals(0, store.gc(Set.of(), Duration.ofHours(24)),
                "the re-upload is as much an upload as the first, and its commit has not arrived yet");
        assertTrue(store.contains(ref), "so the blob is still there for that commit to reference");
    }

    @Test
    void anUploadedBlobSurvivesUntilTheCommitThatReferencesItCanLandOrExpire() {
        InMemoryBlobStore store = new InMemoryBlobStore();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("P", projectWithFile("seed"), LOG); // an existing project, so the walk has something to walk

        // The client's first round trip: the bytes are in the store, and no version references them yet.
        BlobRef uploaded = store.put("the attachment the user just added".getBytes());

        // An operator's collection pass, scheduled with no knowledge of what is in flight.
        new BlobGarbageCollector(store, new RepositoryReachableBlobs(service)).collect();

        assertTrue(store.contains(uploaded),
                "a blob uploaded a moment ago, whose commit has not been made yet, was collected. The commit "
                        + "that follows will succeed and reference a hash that no longer exists — a dangling "
                        + "attachment in permanent history, which no later pass can repair because the bytes are "
                        + "gone. The keep-set is computed from committed versions, so it is correct and simply "
                        + "cannot see an upload in flight; the store is what has to hold a new blob long enough "
                        + "for its commit to arrive.");

        // And the second round trip lands on a repository that can still serve the attachment.
        service.commit("P", Branch.DEFAULT, service.headOf("P", Branch.DEFAULT),
                new ChangePackage(List.of(new AttributeOperation(
                        FILE, FileNodes.BLOB_HASH, "seed", uploaded.hash())), LOG),
                LOG, "alice");
        assertNotNull(store.get(uploaded),
                "and the committed version's attachment must still be readable");
    }
}
