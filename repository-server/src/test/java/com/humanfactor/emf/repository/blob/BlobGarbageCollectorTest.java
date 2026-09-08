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
import com.humanfactor.emf.repository.version.Version;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The blob GC pass (spec §14.6): {@link BlobGarbageCollector} driven by the production
 * {@link RepositoryReachableBlobs} walk over a real {@link RepositoryService}. It proves the caller the store's
 * {@code gc} always expected — sweeping unreferenced blobs — and the history-retention invariant: a blob a
 * <em>historical</em> version still references is never collected, even after the head stops referencing it.
 *
 * <p>Every collection here passes {@link Duration#ZERO} for the upload grace, so reachability alone decides. The
 * grace protects blobs uploaded within the last day, and these blobs are created and collected in the same
 * millisecond — left at its default, every assertion below would pass for the wrong reason.
 * {@code GcDoesNotCollectAnUncommittedUploadTest} covers the grace itself.
 */
class BlobGarbageCollectorTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final ModelElementId FILE = ModelElementId.fromString("f0");

    private static InMemoryProject projectWithFile(String blobHash) {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement file = new InMemoryModelElement(FILE, FileNodes.TYPE);
        file.setAttribute(FileNodes.BLOB_HASH, blobHash);
        project.addElement(file);
        return project;
    }

    @Test
    void collectsUnreferencedBlobsAndKeepsHistoricallyReferencedOnes() {
        InMemoryBlobStore store = new InMemoryBlobStore();
        // The store hashes by content, and a File node's blobHash is that same hash — so seed via put() and pin
        // the File node to the returned reference.
        BlobRef head = store.put("head-content".getBytes());       // referenced by the head version
        BlobRef historical = store.put("historical-content".getBytes()); // referenced only after we re-point away
        BlobRef orphan = store.put("orphan-content".getBytes());   // referenced by no version

        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        // v1 references the "historical" blob...
        Version v1 = service.share("P", projectWithFile(historical.hash()), LOG);
        // ...v2 re-points the File node's hash to "head", so "historical" is now referenced only by v1's history.
        AttributeOperation rehash =
                new AttributeOperation(FILE, FileNodes.BLOB_HASH, historical.hash(), head.hash());
        service.commit("P", Branch.DEFAULT, v1.id(), new ChangePackage(List.of(rehash), LOG), LOG, "alice");

        int collected = new BlobGarbageCollector(store, new RepositoryReachableBlobs(service), Duration.ZERO).collect();

        assertEquals(1, collected, "only the orphan is collected");
        assertTrue(store.contains(head), "the head-referenced blob is kept");
        assertTrue(store.contains(historical), "a blob referenced only by history is kept");
        assertFalse(store.contains(orphan), "a blob no version references is collected");
    }

    @Test
    void aFreshRepositoryKeepsNothingSoEveryBlobIsCollected() {
        InMemoryBlobStore store = new InMemoryBlobStore();
        store.put("a".getBytes());
        store.put("b".getBytes());
        RepositoryService empty = new RepositoryService(new InMemoryPersistenceProvider());

        int collected = new BlobGarbageCollector(store, new RepositoryReachableBlobs(empty), Duration.ZERO)
                .collect();

        assertEquals(2, collected, "with no projects the keep-set is empty, so all blobs are collected");
    }
}
