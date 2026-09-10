package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.api.AlreadyExistsException;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Version;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Round-trips a project's full history through {@link RepositoryService#exportHistory} /
 * {@link RepositoryService#importHistory}: a trunk-plus-branch-plus-merge graph exported from one server imports
 * verbatim into another as a new project, preserving version ids, links, messages, and resolved state.
 */
class ProjectHistoryExportImportTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "seed");

    @Test
    void exportedHistoryImportsVerbatimAsANewProject() {
        RepositoryService source = new RepositoryService(new InMemoryPersistenceProvider());

        // Seed a real graph: v0 (share) -> v1 (trunk) -> fork feature -> v2 (feature) -> v3 (trunk) -> v4 (merge).
        Project initial = library("Orders");
        ModelElementId libraryId = initial.elementIds().iterator().next();
        source.share("orig", initial, LOG, "http://example/lib");
        Version t1 = source.commit("orig", "trunk", rename(libraryId, "Orders v1"), LOG);
        source.createBranch("orig", t1.id(), "feature");
        Version feature = source.commit("orig", "feature", rename(libraryId, "Feature edit"), LOG);
        source.commit("orig", "trunk", rename(libraryId, "Trunk edit"), LOG);
        Version merge = source.commitMerge("orig", "trunk", feature.id(), rename(libraryId, "Merge feature"), LOG);

        List<Version> originalHistory = source.getHistory("orig", "trunk");
        Project originalHead = source.resolve("orig", merge.id());

        // Export, then import into a fresh server under a new id.
        byte[] bundle = source.exportHistory("orig");
        assertNotNull(bundle);
        assertTrue(bundle.length > 0);

        RepositoryService target = new RepositoryService(new InMemoryPersistenceProvider());
        target.importHistory("copy", bundle);

        // The imported project has the same trunk history (ids, sequences, messages) and the same head state.
        List<Version> importedHistory = target.getHistory("copy", "trunk");
        assertEquals(originalHistory.size(), importedHistory.size(), "trunk history length preserved");
        for (int i = 0; i < originalHistory.size(); i++) {
            Version a = originalHistory.get(i);
            Version b = importedHistory.get(i);
            assertEquals(a.id(), b.id(), "version id preserved at " + i);
            assertEquals(a.sequence(), b.sequence(), "sequence preserved at " + i);
            assertEquals(a.previous(), b.previous(), "previous preserved at " + i);
            assertEquals(a.mergedFrom(), b.mergedFrom(), "mergedFrom preserved at " + i);
        }
        // The feature branch and the merge edge survived.
        assertTrue(target.getBranches("copy").stream().anyMatch(br -> br.name().equals("feature")),
                "feature branch preserved");
        assertEquals(merge.mergedFrom(),
                target.getHistory("copy", "trunk").get(importedHistory.size() - 1).mergedFrom(),
                "merge parent preserved on the head");
        assertEquals("http://example/lib", target.metamodel("copy").orElse(null), "metamodel id preserved");
        assertEquals(name(originalHead, libraryId), name(target.resolve("copy", merge.id()), libraryId),
                "resolved head state preserved");

        // Importing over an existing project id is refused — and says so as itself. This asserted
        // IllegalStateException while that was the only thing a collision could be; the transports mapped that type
        // wholesale to 409, which is how a datastore failure came to reach clients claiming a stale base. With the
        // blanket rule gone, a collision needs its own type or it reads as a server fault.
        assertThrows(AlreadyExistsException.class, () -> target.importHistory("copy", bundle));
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static Project library(String name) {
        InMemoryProject project = new InMemoryProject();
        ModelElement library = ModelElement.create(ModelElementId.create(), "Library");
        library.setAttribute("name", name);
        project.addElement(library);
        return project;
    }

    private static ChangePackage rename(ModelElementId id, String to) {
        AbstractOperation op = new AttributeOperation(id, "name", null, to);
        return new ChangePackage(List.of(op), LOG);
    }

    private static String name(Project project, ModelElementId id) {
        return String.valueOf(project.element(id).attributes().get("name"));
    }
}
