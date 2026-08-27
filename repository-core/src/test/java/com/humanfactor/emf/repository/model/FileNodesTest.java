package com.humanfactor.emf.repository.model;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Blob reachability for File nodes (offline-client spec §9.5): the set a blob GC must keep, across one state and across all
 * retained versions.
 */
class FileNodesTest {

    private static InMemoryProject projectWithFiles(String... hashes) {
        InMemoryProject project = new InMemoryProject();
        int i = 0;
        for (String hash : hashes) {
            InMemoryModelElement file = new InMemoryModelElement(ModelElementId.fromString("f" + i++), FileNodes.TYPE);
            file.setAttribute(FileNodes.BLOB_HASH, hash);
            project.addElement(file);
        }
        // a non-file element must not contribute a hash
        InMemoryModelElement model = new InMemoryModelElement(ModelElementId.fromString("m0"), "Model");
        model.setAttribute("blobHash", "not-a-file-hash");
        project.addElement(model);
        return project;
    }

    @Test
    void collectsBlobHashesOfFileNodesOnly() {
        InMemoryProject project = projectWithFiles("h1", "h2");
        Set<String> reachable = FileNodes.reachableBlobHashes(project);
        assertEquals(Set.of("h1", "h2"), reachable);
        assertFalse(reachable.contains("not-a-file-hash"), "a non-File element does not pin a blob");
    }

    @Test
    void unionsAcrossRetainedVersions() {
        Project v1 = projectWithFiles("h1");
        Project v2 = projectWithFiles("h1", "h2"); // h2 attached later
        Project v3 = projectWithFiles("h2");       // h1 removed at head, still referenced by history

        Set<String> reachable = FileNodes.reachableBlobHashes(List.of(v1, v2, v3));

        assertTrue(reachable.contains("h1"), "a blob referenced only by history stays reachable");
        assertTrue(reachable.contains("h2"));
        assertEquals(Set.of("h1", "h2"), reachable);
    }

    @Test
    void isFileRecognizesTheType() {
        InMemoryModelElement file = new InMemoryModelElement(ModelElementId.fromString("f"), FileNodes.TYPE);
        InMemoryModelElement folder = new InMemoryModelElement(ModelElementId.fromString("d"), "Folder");
        assertTrue(FileNodes.isFile(file));
        assertFalse(FileNodes.isFile(folder));
    }
}
