package com.humanfactor.emf.repository.clientkit.emf.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.emf.EmfProjectWithFiles;
import com.humanfactor.emf.repository.clientkit.files.Attachment;
import com.humanfactor.emf.repository.clientkit.files.FileNodeStore;
import com.humanfactor.emf.repository.model.FileNodes;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;

/**
 * The {@link FileNodeStore} of a whole-project EMF handle ({@link EmfWorkspaceProject#files()}): flat, because such
 * a project has no structure tree, so the only folder is the root, {@code ""}. A {@code BlobService} over it uploads
 * and reads attachment content as it does over a workbench project's folders.
 *
 * <p>Each change is applied to the project and recorded as a pending operation, as
 * {@code ProjectSpaceFileNodeStore} does, so it is committed, kept and reverted with the model's own edits. The
 * nodes live beside the EMF model ({@link EmfProjectWithFiles}), under ids that start with {@code file:}.
 */
final class EmfFileNodes implements FileNodeStore {

    private static final String NAME = "name";

    private final ProjectSpace space;
    private final InMemoryProject files;

    EmfFileNodes(ProjectSpace space, InMemoryProject files) {
        this.space = Objects.requireNonNull(space, "space");
        this.files = Objects.requireNonNull(files, "files");
    }

    @Override
    public Attachment addFile(String folderPath, String name, String blobHash, long size, String contentType) {
        requireRoot(folderPath);
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(blobHash, "blobHash");
        return space.onModelThread(() -> {
            ModelElementId id = ModelElementId.fromString(EmfProjectWithFiles.FILE_ID_PREFIX + UUID.randomUUID());
            InMemoryModelElement file = new InMemoryModelElement(id, FileNodes.TYPE);
            file.setAttribute(NAME, name);
            file.setAttribute(FileNodes.BLOB_HASH, blobHash);
            file.setAttribute(FileNodes.SIZE, size);
            file.setAttribute(FileNodes.CONTENT_TYPE, contentType);
            applyRecord(new CreateDeleteOperation(file, false));
            return read(id);
        });
    }

    @Override
    public void replace(ModelElementId id, String newBlobHash, long newSize) {
        space.runOnModelThread(() -> {
            ModelElement file = existing(id);
            applyRecord(new AttributeOperation(id, FileNodes.BLOB_HASH, file.getAttribute(FileNodes.BLOB_HASH),
                    newBlobHash));
            Object oldSize = file.getAttribute(FileNodes.SIZE);
            if (!(oldSize instanceof Number n) || n.longValue() != newSize) {
                applyRecord(new AttributeOperation(id, FileNodes.SIZE, oldSize, newSize));
            }
        });
    }

    @Override
    public void remove(ModelElementId id) {
        space.runOnModelThread(() -> applyRecord(new CreateDeleteOperation(existing(id).deepCopy(), true)));
    }

    @Override
    public List<Attachment> list(String folderPath) {
        requireRoot(folderPath);
        return space.onModelThread(() -> {
            List<Attachment> out = new ArrayList<>();
            for (ModelElementId id : files.elementIds()) {
                out.add(read(id));
            }
            return out;
        });
    }

    @Override
    public Set<String> referencedHashes() {
        return space.onModelThread(() -> FileNodes.reachableBlobHashes(files));
    }

    private void applyRecord(AbstractOperation operation) {
        operation.apply(space.project());
        space.record(operation);
    }

    private ModelElement existing(ModelElementId id) {
        ModelElement file = EmfProjectWithFiles.isFileId(id) ? files.element(id) : null;
        if (file == null) {
            throw new IllegalArgumentException("no File node " + id + " in " + space.projectId());
        }
        return file;
    }

    private Attachment read(ModelElementId id) {
        ModelElement file = files.elementForReading(id);
        Object name = file.getAttribute(NAME);
        Object hash = file.getAttribute(FileNodes.BLOB_HASH);
        Object size = file.getAttribute(FileNodes.SIZE);
        Object contentType = file.getAttribute(FileNodes.CONTENT_TYPE);
        String n = name == null ? null : name.toString();
        return new Attachment(id, n, n, hash == null ? null : hash.toString(),
                size instanceof Number number ? number.longValue() : 0L,
                contentType == null ? null : contentType.toString());
    }

    private static void requireRoot(String folderPath) {
        if (folderPath != null && !folderPath.isEmpty() && !folderPath.equals("/")) {
            throw new IllegalArgumentException("a whole-project EMF handle has no folders, only the root \"\": "
                    + folderPath);
        }
    }
}
