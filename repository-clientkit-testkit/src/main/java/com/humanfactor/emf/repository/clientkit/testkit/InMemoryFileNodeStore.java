package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.FileNodeStore;
import com.humanfactor.emf.repository.model.ModelElementId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A reusable in-memory {@link FileNodeStore} for tests and offline development: {@code File} nodes keyed by id,
 * addressed by their folder path. Verified against {@link FileNodeStoreContract}, so it behaves like the real
 * {@code ProjectSpaceFileNodeStore} for everything the seam guarantees.
 */
public final class InMemoryFileNodeStore implements FileNodeStore {

    private final Map<ModelElementId, Attachment> nodes = new LinkedHashMap<>();

    @Override
    public Attachment addFile(String folderPath, String name, String blobHash, long size, String contentType) {
        Attachment attachment = new Attachment(ModelElementId.create(), name, join(folderPath, name), blobHash, size,
                contentType);
        nodes.put(attachment.id(), attachment);
        return attachment;
    }

    @Override
    public void replace(ModelElementId id, String newBlobHash, long newSize) {
        Attachment old = nodes.get(id);
        if (old != null) {
            nodes.put(id, new Attachment(id, old.name(), old.path(), newBlobHash, newSize, old.contentType()));
        }
    }

    @Override
    public void remove(ModelElementId id) {
        nodes.remove(id);
    }

    @Override
    public List<Attachment> list(String folderPath) {
        List<Attachment> out = new ArrayList<>();
        for (Attachment attachment : nodes.values()) {
            if (attachment.path().equals(join(folderPath, attachment.name()))) {
                out.add(attachment);
            }
        }
        return out;
    }

    @Override
    public Set<String> referencedHashes() {
        Set<String> hashes = new LinkedHashSet<>();
        for (Attachment attachment : nodes.values()) {
            hashes.add(attachment.blobHash());
        }
        return hashes;
    }

    private static String join(String folder, String name) {
        return folder.endsWith("/") ? folder + name : folder + "/" + name;
    }
}
