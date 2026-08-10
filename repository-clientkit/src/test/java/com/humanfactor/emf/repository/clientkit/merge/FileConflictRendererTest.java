package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.model.FileNodes;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the M6 choose-side rendering of M9 file-attachment conflicts (drill-down
 * {@code vellum-rcp-file-attachments.md} §8): a two-sided {@code blobHash} collision on a {@code File} node renders
 * as a file row (name + short hash + size), everything else falls through to the ordinary op-text renderer.
 */
class FileConflictRendererTest {

    private static final ModelElementId FILE_ID = ModelElementId.fromString("file-1");
    private static final String BASE = "1111111111111111111111111111111111111111111111111111111111111111";
    private static final String LOCAL = "aaaaaaaaaaaa1111111111111111111111111111111111111111111111111111";
    private static final String INCOMING = "bbbbbbbbbbbb2222222222222222222222222222222222222222222222222222";

    private final InMemoryProject project = new InMemoryProject();
    private final FileConflictRenderer renderer = new FileConflictRenderer(project);

    FileConflictRendererTest() {
        ModelElement file = ModelElement.create(FILE_ID, FileNodes.TYPE);
        file.setAttribute(Structure.NAME, "logo.png");
        file.setAttribute(FileNodes.BLOB_HASH, BASE);
        file.setAttribute(FileNodes.SIZE, 1024L);
        file.setAttribute(FileNodes.CONTENT_TYPE, "image/png");
        project.addElement(file);
    }

    private static AttributeOperation set(ModelElementId id, String feature, Object oldValue, Object newValue) {
        return new AttributeOperation(id, feature, oldValue, newValue);
    }

    /** Both sides replace the file's bytes (blobHash + size). */
    private Decision fileReplaceConflict() {
        return new Decision(
                List.of(set(FILE_ID, FileNodes.BLOB_HASH, BASE, LOCAL), set(FILE_ID, FileNodes.SIZE, 1024L, 2048L)),
                List.of(set(FILE_ID, FileNodes.BLOB_HASH, BASE, INCOMING), set(FILE_ID, FileNodes.SIZE, 1024L, 4096L)));
    }

    @Test
    void rendersAFileConflictAsAChooseSideFileRow() {
        String row = renderer.render(fileReplaceConflict());
        assertTrue(row.contains("logo.png"), row);
        assertTrue(row.contains("aaaaaaaaaaaa…"), "short local hash: " + row);
        assertTrue(row.contains("bbbbbbbbbbbb…"), "short incoming hash: " + row);
        assertTrue(row.contains("2.0 KB"), "local size: " + row);
        assertTrue(row.contains("4.0 KB"), "incoming size: " + row);
        assertTrue(row.contains("yours") && row.contains("incoming"), "choose-side vocabulary: " + row);
    }

    @Test
    void detectExposesStructuredMetadataForRicherRows() {
        FileConflict c = FileConflicts.detect(fileReplaceConflict(), project).orElseThrow();
        assertEquals(FILE_ID, c.fileId());
        assertEquals("logo.png", c.name());
        assertEquals(LOCAL, c.localHash());
        assertEquals(INCOMING, c.incomingHash());
        assertEquals(2048L, c.localSize());
        assertEquals(4096L, c.incomingSize());
        assertEquals("aaaaaaaaaaaa…", c.shortLocalHash());
        assertTrue(c.differs());
    }

    @Test
    void fallsBackToOpTextForNonFileConflicts() {
        ModelElementId thing = ModelElementId.fromString("thing");
        project.addElement(ModelElement.create(thing, "Thing"));
        Decision d = new Decision(List.of(set(thing, "name", "a", "b")), List.of(set(thing, "name", "a", "c")));

        assertTrue(FileConflicts.detect(d, project).isEmpty(), "not a file conflict");
        assertEquals(DecisionRenderer.basic().render(d), renderer.render(d), "delegates to the basic renderer");
    }

    @Test
    void notMatchedWhenOnlyOneSideRepointsTheHash() {
        // Local replaces the bytes; the incoming side only renamed the file — not a two-sided content collision.
        Decision d = new Decision(
                List.of(set(FILE_ID, FileNodes.BLOB_HASH, BASE, LOCAL)),
                List.of(set(FILE_ID, Structure.NAME, "logo.png", "brand.png")));
        assertTrue(FileConflicts.detect(d, project).isEmpty());
        assertEquals(DecisionRenderer.basic().render(d), renderer.render(d));
    }

    @Test
    void sizeFallsBackToTheNodesCurrentSizeWhenASideOmitsIt() {
        // Local repoints only blobHash (no size op) → its size reflects the node's current attribute (1024).
        Decision d = new Decision(
                List.of(set(FILE_ID, FileNodes.BLOB_HASH, BASE, LOCAL)),
                List.of(set(FILE_ID, FileNodes.BLOB_HASH, BASE, INCOMING), set(FILE_ID, FileNodes.SIZE, 1024L, 4096L)));
        FileConflict c = FileConflicts.detect(d, project).orElseThrow();
        assertEquals(1024L, c.localSize());
        assertEquals(4096L, c.incomingSize());
    }

    @Test
    void notAFileConflictWhenTheElementIsNotAFileNode() {
        // A blobHash-named attribute on a non-File element must not be mistaken for a file conflict.
        ModelElementId model = ModelElementId.fromString("model");
        project.addElement(ModelElement.create(model, "Widget"));
        Decision d = new Decision(
                List.of(set(model, FileNodes.BLOB_HASH, BASE, LOCAL)),
                List.of(set(model, FileNodes.BLOB_HASH, BASE, INCOMING)));
        assertTrue(FileConflicts.detect(d, project).isEmpty());
    }

    @Test
    void humanBytesFormatsUnits() {
        assertEquals("512 B", FileConflictRenderer.humanBytes(512));
        assertEquals("1.0 KB", FileConflictRenderer.humanBytes(1024));
        assertEquals("1.5 KB", FileConflictRenderer.humanBytes(1536));
        assertEquals("4.0 MB", FileConflictRenderer.humanBytes(4L * 1024 * 1024));
        assertFalse(FileConflictRenderer.humanBytes(2048).contains("2048"));
    }
}
