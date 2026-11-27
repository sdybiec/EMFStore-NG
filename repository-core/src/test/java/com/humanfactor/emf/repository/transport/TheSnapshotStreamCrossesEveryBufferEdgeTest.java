package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The workspace's snapshot stream survives wherever its buffers' edges fall (Sonoteca D-1029).
 *
 * <p>{@code writeProjectStream} and {@code readProjectStream} moved onto the checkout's own unlocked buffers,
 * because under the JDK's the lock was 47% of writing a 628,146-element project and a fifth of reading it. The
 * buffers' contract is held byte by byte by {@code TheCheckoutBuffersKeepEveryByteTest}; this holds the stream:
 * strings either side of the 64 KiB buffer, a source that gives a few bytes at a time, and a sink that takes them a
 * few at a time.
 */
class TheSnapshotStreamCrossesEveryBufferEdgeTest {

    private static final int BUFFER = 1 << 16;

    @Test
    void aProjectReadBackAFewBytesAtATimeIsTheSameProject() throws IOException {
        InMemoryProject project = aProjectOfStringsAroundTheBufferSize();

        Project read = WireCodec.readProjectStream(new FilterInputStream(new ByteArrayInputStream(write(project))) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return super.read(b, off, Math.min(len, 7));
            }
        });

        assertEquals(wire(project), wire(read));
    }

    @Test
    void whatIsWrittenDoesNotDependOnHowTheSinkTakesIt() throws IOException {
        InMemoryProject project = aProjectOfStringsAroundTheBufferSize();
        ByteArrayOutputStream piecemeal = new ByteArrayOutputStream();

        WireCodec.writeProjectStream(project, new FilterOutputStream(piecemeal) {
            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                for (int i = 0; i < len; i += 5) {
                    out.write(b, off + i, Math.min(5, len - i));
                }
            }
        });

        assertArrayEquals(write(project), piecemeal.toByteArray());
    }

    @Test
    void everythingWrittenIsInTheSinkWhenTheWriteReturns() throws IOException {
        // Nothing closes the stream's own buffer; its flush at the end is what puts the tail in the sink.
        InMemoryProject project = aProjectOfStringsAroundTheBufferSize();

        byte[] bytes = write(project);

        assertEquals(wire(project), wire(WireCodec.readProjectStream(new ByteArrayInputStream(bytes))));
    }

    private static InMemoryProject aProjectOfStringsAroundTheBufferSize() {
        InMemoryProject project = new InMemoryProject();
        int[] lengths = {0, 1, 3, BUFFER - 9, BUFFER - 1, BUFFER, BUFFER + 1, 3 * BUFFER + 17, 11, 2};
        for (int i = 0; i < lengths.length * 40; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e-" + i), "Book");
            e.setAttribute("text", "é".repeat(lengths[i % lengths.length] / 2) + "x".repeat(lengths[i % lengths.length] % 2));
            e.setAttribute("n", (long) i);
            e.attributeValues("tags").add("t" + i);
            project.addElement(e);
        }
        return project;
    }

    private static byte[] write(Project project) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        WireCodec.writeProjectStream(project, out);
        return out.toByteArray();
    }

    private static Map<String, Object> wire(Project project) {
        Map<String, Object> byId = new TreeMap<>();
        for (ModelElementId id : project.elementIds()) {
            byId.put(id.value(), WireCodec.encodeElement(project.elementForReading(id)));
        }
        return byId;
    }
}
