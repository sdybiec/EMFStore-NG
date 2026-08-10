package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.model.FileNodes;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Recognizes a {@link Decision} as a file-attachment conflict and extracts its {@link FileConflict} metadata
 * against the project (drill-down {@code vellum-rcp-file-attachments.md} §8). A file conflict is exactly: both
 * sides carry a {@code blobHash} {@link AttributeOperation} on the <em>same</em> {@code File} node, at different
 * values. Anything else — a non-file element, a one-sided change, a delete-vs-edit — is not matched here and falls
 * through to the ordinary {@link DecisionRenderer}.
 */
public final class FileConflicts {

    private FileConflicts() {
    }

    /** The {@link FileConflict} for a two-sided {@code blobHash} collision on a {@code File} node, if this is one. */
    public static Optional<FileConflict> detect(Decision decision, Project project) {
        if (decision == null || project == null) {
            return Optional.empty();
        }
        List<AttributeOperation> local = attributeOps(decision.localOperations());
        List<AttributeOperation> incoming = attributeOps(decision.incomingOperations());

        ModelElementId fileId = commonFileId(local, incoming, project);
        if (fileId == null) {
            return Optional.empty();
        }
        String localHash = hashValue(local, fileId);
        String incomingHash = hashValue(incoming, fileId);
        if (localHash == null || incomingHash == null) {
            return Optional.empty(); // needs a blobHash change on both sides to be a choose-side file conflict
        }
        ModelElement element = project.element(fileId);
        String name = str(element.getAttribute(Structure.NAME));
        long localSize = sizeValue(local, fileId, element);
        long incomingSize = sizeValue(incoming, fileId, element);
        return Optional.of(new FileConflict(fileId, name != null ? name : fileId.toString(),
                localHash, localSize, incomingHash, incomingSize));
    }

    /** The single File-node id that carries a {@code blobHash} op on both sides, or {@code null} if not exactly one. */
    private static ModelElementId commonFileId(List<AttributeOperation> local, List<AttributeOperation> incoming,
                                               Project project) {
        ModelElementId candidate = null;
        for (AttributeOperation op : local) {
            if (!FileNodes.BLOB_HASH.equals(op.featureName())) {
                continue;
            }
            ModelElementId id = op.modelElementId();
            if (!isFileNode(project, id) || !touches(incoming, id, FileNodes.BLOB_HASH)) {
                continue;
            }
            if (candidate != null && !candidate.equals(id)) {
                return null; // more than one conflicting file — not a single-file row
            }
            candidate = id;
        }
        return candidate;
    }

    private static boolean isFileNode(Project project, ModelElementId id) {
        ModelElement element = project.element(id);
        return element != null && FileNodes.isFile(element);
    }

    private static boolean touches(List<AttributeOperation> ops, ModelElementId id, String feature) {
        return ops.stream().anyMatch(op -> id.equals(op.modelElementId()) && feature.equals(op.featureName()));
    }

    private static String hashValue(List<AttributeOperation> ops, ModelElementId id) {
        return ops.stream()
                .filter(op -> id.equals(op.modelElementId()) && FileNodes.BLOB_HASH.equals(op.featureName()))
                .map(op -> str(op.newValue()))
                .findFirst().orElse(null);
    }

    private static long sizeValue(List<AttributeOperation> ops, ModelElementId id, ModelElement element) {
        return ops.stream()
                .filter(op -> id.equals(op.modelElementId()) && FileNodes.SIZE.equals(op.featureName()))
                .map(AttributeOperation::newValue)
                .filter(v -> v instanceof Number)
                .map(v -> ((Number) v).longValue())
                .findFirst()
                .orElseGet(() -> asLong(element == null ? null : element.getAttribute(FileNodes.SIZE)));
    }

    /** Flattens each side (unwrapping composites) to just its leaf {@link AttributeOperation}s. */
    private static List<AttributeOperation> attributeOps(List<AbstractOperation> operations) {
        List<AttributeOperation> out = new ArrayList<>();
        collect(operations, out);
        return out;
    }

    private static void collect(List<AbstractOperation> operations, List<AttributeOperation> out) {
        for (AbstractOperation op : operations) {
            if (op instanceof AttributeOperation attribute) {
                out.add(attribute);
            }
            List<AbstractOperation> subs = op.subOperations();
            if (subs != null && !subs.isEmpty()) {
                collect(subs, out);
            }
        }
    }

    private static long asLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }
}
