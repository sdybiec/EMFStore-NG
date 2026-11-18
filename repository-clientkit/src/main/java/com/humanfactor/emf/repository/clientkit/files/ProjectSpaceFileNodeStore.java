package com.humanfactor.emf.repository.clientkit.files;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.client.workspace.directory.FolderDeletePolicy;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.model.FileNodes;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Production {@link FileNodeStore} over a {@link ProjectSpace} and its {@link DirectoryFacade}. Every mutation is
 * an ordinary recorded structure change on the project's pending change package, so attachments commit, check out,
 * and merge with the project. {@code referencedHashes()} reuses the SDK's {@link FileNodes#reachableBlobHashes}
 * (the same set the server's blob GC treats as reachable). Depends only on {@code repository-client} (ADR 0001).
 */
public final class ProjectSpaceFileNodeStore implements FileNodeStore {

    private final ProjectSpace space;
    private final DirectoryFacade directory;

    public ProjectSpaceFileNodeStore(ProjectSpace space) {
        this.space = Objects.requireNonNull(space, "space");
        this.directory = new DirectoryFacade(space);
    }

    @Override
    public Attachment addFile(String folderPath, String name, String blobHash, long size, String contentType) {
        return space.onModelThread(() -> {
            ModelElementId id = directory.createFile(folderPath, name, blobHash, size, contentType);
            return new Attachment(id, name, directory.pathOf(id), blobHash, size, contentType);
        });
    }

    @Override
    public void replace(ModelElementId id, String newBlobHash, long newSize) {
        space.runOnModelThread(() -> replaceHere(id, newBlobHash, newSize));
    }

    private void replaceHere(ModelElementId id, String newBlobHash, long newSize) {
        directory.setBlobHash(id, newBlobHash); // applies + records the blobHash change
        long oldSize = longAttr(space.project().element(id), FileNodes.SIZE);
        if (oldSize != newSize) {
            // Apply locally as well as record, so a subsequent list()/reachability sees the new size before commit
            // — mirroring DirectoryFacade.applyRecord (record() alone only queues the op for the next commit).
            AttributeOperation sizeChange = new AttributeOperation(id, FileNodes.SIZE, oldSize, newSize);
            sizeChange.apply(space.project());
            space.record(sizeChange);
        }
    }

    @Override
    public void remove(ModelElementId id) {
        // A File has no children; the policy never applies.
        space.runOnModelThread(() -> directory.delete(id, FolderDeletePolicy.REQUIRE_EMPTY));
    }

    @Override
    public List<Attachment> list(String folderPath) {
        return space.onModelThread(() -> listHere(folderPath));
    }

    private List<Attachment> listHere(String folderPath) {
        List<Attachment> out = new ArrayList<>();
        for (DirNode node : directory.list(folderPath)) {
            if (node.kind() == NodeKind.FILE) {
                out.add(read(node));
            }
        }
        return out;
    }

    @Override
    public Set<String> referencedHashes() {
        // On the model's thread (ProjectSpace#useModelThread): a commit's blob upload asks this from its worker,
        // and it walks the whole project. The upload itself stays on the worker.
        return space.onModelThread(() -> FileNodes.reachableBlobHashes(space.project()));
    }

    private Attachment read(DirNode node) {
        ModelElement element = space.project().element(node.id());
        String hash = str(element.getAttribute(FileNodes.BLOB_HASH));
        long size = longAttr(element, FileNodes.SIZE);
        String contentType = str(element.getAttribute(FileNodes.CONTENT_TYPE));
        return new Attachment(node.id(), node.name(), node.path(), hash, size, contentType);
    }

    private static long longAttr(ModelElement element, String feature) {
        Object value = element == null ? null : element.getAttribute(feature);
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }
}
