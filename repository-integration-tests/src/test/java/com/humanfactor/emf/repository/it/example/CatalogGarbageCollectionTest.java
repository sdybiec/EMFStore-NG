package com.humanfactor.emf.repository.it.example;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Garbage collection for the server-wide metamodel catalog (Option B(ii); §9.9 deferred item): reclaims
 * content-addressed blobs that <b>no project references</b>. A metamodel is referenced when some project records its
 * nsURI as its metamodel id (ADR 0008), so {@code collectCatalogGarbage} drops catalog entries for unreferenced nsURIs
 * and frees any blob no surviving entry still points to — while a blob shared (by content address) with a still-live
 * metamodel is kept. Exercised directly against {@link RepositoryService} — GC is an operator maintenance operation,
 * not a client call.
 */
class CatalogGarbageCollectionTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");
    private static final String M1 = "http://vellum.test/gc/m1";
    private static final String M2 = "http://vellum.test/gc/m2";
    private static final String ORPHAN = "http://vellum.test/gc/orphan";

    private RepositoryService service;

    @BeforeEach
    void repository() {
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    @Test
    void unreferencedCatalogBlobsAreReclaimed() {
        byte[] m1 = "m1-ecore".getBytes(StandardCharsets.UTF_8);
        byte[] orphan = "orphan-ecore".getBytes(StandardCharsets.UTF_8);
        shareWithMetamodel("p1", M1);
        service.putCatalogMetamodel(M1, m1);
        service.putCatalogMetamodel(ORPHAN, orphan); // no project records this nsURI

        assertTrue(service.catalogNsUris().containsAll(java.util.Set.of(M1, ORPHAN)));

        assertEquals(1, service.collectCatalogGarbage(), "the one unreferenced blob is reclaimed");
        assertArrayEquals(m1, service.catalogMetamodel(M1).orElseThrow(), "a referenced metamodel is kept");
        assertTrue(service.catalogMetamodel(ORPHAN).isEmpty(), "the orphan metamodel is gone");
        assertEquals(java.util.Set.of(M1), service.catalogNsUris());
        assertEquals(0, service.collectCatalogGarbage(), "GC is idempotent");
    }

    @Test
    void deletingAProjectMakesItsMetamodelReclaimable() {
        shareWithMetamodel("p1", M1);
        shareWithMetamodel("p2", M2);
        service.putCatalogMetamodel(M1, "m1".getBytes(StandardCharsets.UTF_8));
        service.putCatalogMetamodel(M2, "m2".getBytes(StandardCharsets.UTF_8));
        assertEquals(0, service.collectCatalogGarbage(), "both metamodels are still referenced");

        service.deleteProject("p2"); // p2's metamodel id is no longer recorded by any project
        assertEquals(1, service.collectCatalogGarbage(), "p2's now-unreferenced metamodel is reclaimed");
        assertTrue(service.catalogMetamodel(M1).isPresent());
        assertTrue(service.catalogMetamodel(M2).isEmpty());
    }

    @Test
    void aBlobSharedWithAReferencedMetamodelIsNotReclaimed() {
        // Content-addressing: an orphan nsURI publishing the *same bytes* as a referenced metamodel shares one blob.
        byte[] shared = "shared-ecore".getBytes(StandardCharsets.UTF_8);
        shareWithMetamodel("p1", M1);
        service.putCatalogMetamodel(M1, shared);
        service.putCatalogMetamodel(ORPHAN, shared); // same content → same content-addressed blob

        // The orphan entry drops, but the blob survives because M1 still references it — so no blob is reclaimed.
        assertEquals(0, service.collectCatalogGarbage(), "a blob still referenced by a live metamodel is kept");
        assertArrayEquals(shared, service.catalogMetamodel(M1).orElseThrow());
        assertTrue(service.catalogMetamodel(ORPHAN).isEmpty(), "the orphan nsURI entry is dropped");
        assertFalse(service.catalogNsUris().contains(ORPHAN));
    }

    private void shareWithMetamodel(String projectId, String nsUri) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString(projectId + "-root"), "Thing"));
        service.share(projectId, project, LOG, nsUri);
    }
}
