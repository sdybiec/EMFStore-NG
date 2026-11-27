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
import java.io.OutputStream;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The checkout's binary codec buffers its own reads and writes, and a checkout survives wherever those buffers'
 * edges fall.
 *
 * <p>It stopped using the JDK's buffered streams because they take a lock on every call (Sonoteca D-1026), and a
 * buffer of its own is a buffer whose edges are this codec's to get right: a value split across two fills, a string
 * longer than the buffer that goes straight to its own array, a source that hands over a few bytes at a time, and a
 * sink that takes them a few at a time. Each test here puts the edges somewhere different.
 */
class ABinaryCheckoutCrossesEveryBufferEdgeTest {

    private static final int BUFFER = 1 << 16;

    @Test
    void aCheckoutReadAFewBytesAtATimeIsTheSameCheckout() throws IOException {
        InMemoryProject project = aProjectOfStringsAroundTheBufferSize();
        byte[] written = write(project);

        WireCodec.BinaryCheckout read = WireCodec.readCheckoutBinary(new Trickle(new ByteArrayInputStream(written), 7));

        assertEquals("v9", read.version());
        assertEquals("trunk", read.branch());
        assertEquals(wire(project), wire(read.project()));
    }

    @Test
    void aCheckoutReadWholeIsTheSameCheckout() throws IOException {
        InMemoryProject project = aProjectOfStringsAroundTheBufferSize();

        WireCodec.BinaryCheckout read = WireCodec.readCheckoutBinary(new ByteArrayInputStream(write(project)));

        assertEquals(wire(project), wire(read.project()));
    }

    @Test
    void whatIsWrittenDoesNotDependOnHowTheSinkTakesIt() throws IOException {
        InMemoryProject project = aProjectOfStringsAroundTheBufferSize();
        ByteArrayOutputStream piecemeal = new ByteArrayOutputStream();

        WireCodec.writeCheckoutBinary("v9", "trunk", project, new FilterOutputStream(piecemeal) {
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
    void everythingWrittenReachesTheSinkByTheEndOfTheWrite() throws IOException {
        // The writer's own buffer is drained by its flush; a checkout whose tail stayed in it would end mid-element.
        InMemoryProject project = aProjectOfStringsAroundTheBufferSize();
        ByteArrayOutputStream sink = new ByteArrayOutputStream();

        WireCodec.writeCheckoutBinary("v9", "trunk", project, sink);

        byte[] bytes = sink.toByteArray();
        assertEquals(0, bytes[bytes.length - 1], "the closing marker is in the sink");
        assertEquals(wire(project), wire(WireCodec.readCheckoutBinary(new ByteArrayInputStream(bytes)).project()));
    }

    // ---- fixtures ------------------------------------------------------------------------------------------

    /** Strings of every length near the buffer's, either side, and one several buffers long. */
    private static InMemoryProject aProjectOfStringsAroundTheBufferSize() {
        InMemoryProject project = new InMemoryProject();
        int[] lengths = {0, 1, 3, BUFFER - 9, BUFFER - 1, BUFFER, BUFFER + 1, 3 * BUFFER + 17, 11, 2};
        for (int i = 0; i < lengths.length * 40; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e-" + i), "Book");
            e.setAttribute("text", "é".repeat(lengths[i % lengths.length] / 2) + "x".repeat(lengths[i % lengths.length] % 2));
            e.setAttribute("n", (long) i);
            e.setAttribute("ratio", i / 7.0);
            e.attributeValues("tags").add("t" + i);
            project.addElement(e);
        }
        return project;
    }

    private static byte[] write(Project project) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        WireCodec.writeCheckoutBinary("v9", "trunk", project, out);
        return out.toByteArray();
    }

    private static Map<String, Object> wire(Project project) {
        Map<String, Object> byId = new TreeMap<>();
        for (ModelElementId id : project.elementIds()) {
            byId.put(id.value(), WireCodec.encodeElement(project.elementForReading(id)));
        }
        return byId;
    }

    /** A source that never hands over more than {@code most} bytes a call, as a slow socket does. */
    private static final class Trickle extends FilterInputStream {
        private final int most;

        Trickle(InputStream in, int most) {
            super(in);
            this.most = most;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return super.read(b, off, Math.min(len, most));
        }
    }
}
