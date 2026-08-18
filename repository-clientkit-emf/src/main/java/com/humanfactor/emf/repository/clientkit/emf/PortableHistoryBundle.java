package com.humanfactor.emf.repository.clientkit.emf;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A <b>self-contained</b> project-history export (B(iii); metamodel distribution): wraps the server's opaque
 * history bytes together with the project's metamodel content — one or more {@code .ecore} blobs keyed by namespace
 * URI — so a history exported from one workbench can be imported into another that does not already have that
 * metamodel. The server stays metamodel-agnostic: it never sees this container; the wrapping and the metamodel
 * registration happen entirely on the client, around the server's {@code exportHistory}/{@code importHistory}.
 *
 * <p>Container format: {@code 'V' 'P'} + version byte, then the length-prefixed server history bytes, then a count and,
 * per metamodel, its {@code nsURI} and length-prefixed {@code .ecore} bytes. A plain server history bundle (no
 * metamodels) is <em>not</em> wrapped — {@link #isPortable} lets an importer accept either.
 */
public final class PortableHistoryBundle {

    private static final int MAGIC_0 = 'V';
    private static final int MAGIC_1 = 'P';
    private static final byte FORMAT_1 = 1;

    private PortableHistoryBundle() {
    }

    /** The unwrapped contents: the server history bytes and the metamodel {@code .ecore} blobs by nsURI. */
    public record Contents(byte[] history, Map<String, byte[]> metamodels) {
    }

    /** Whether {@code data} is a portable bundle (vs a plain server history bundle). */
    public static boolean isPortable(byte[] data) {
        return data != null && data.length >= 2 && (data[0] & 0xFF) == MAGIC_0 && (data[1] & 0xFF) == MAGIC_1;
    }

    /** Wraps server {@code history} bytes with the metamodel {@code .ecore} blobs (by nsURI) into a portable bundle. */
    public static byte[] pack(byte[] history, Map<String, byte[]> metamodels) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeByte(MAGIC_0);
            out.writeByte(MAGIC_1);
            out.writeByte(FORMAT_1);
            out.writeInt(history.length);
            out.write(history);
            out.writeInt(metamodels.size());
            for (Map.Entry<String, byte[]> metamodel : metamodels.entrySet()) {
                out.writeUTF(metamodel.getKey());
                out.writeInt(metamodel.getValue().length);
                out.write(metamodel.getValue());
            }
        } catch (IOException impossible) {
            throw new UncheckedIOException("packing a portable history bundle to memory should not fail", impossible);
        }
        return buffer.toByteArray();
    }

    /** Unwraps a portable bundle produced by {@link #pack}. */
    public static Contents unpack(byte[] data) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readByte() != MAGIC_0 || in.readByte() != MAGIC_1) {
                throw new IllegalArgumentException("not a portable history bundle");
            }
            byte format = in.readByte();
            if (format != FORMAT_1) {
                throw new IllegalArgumentException("unsupported portable-bundle format: " + format);
            }
            byte[] history = new byte[in.readInt()];
            in.readFully(history);
            int count = in.readInt();
            Map<String, byte[]> metamodels = new LinkedHashMap<>();
            for (int i = 0; i < count; i++) {
                String nsUri = in.readUTF();
                byte[] ecore = new byte[in.readInt()];
                in.readFully(ecore);
                metamodels.put(nsUri, ecore);
            }
            return new Contents(history, metamodels);
        } catch (IOException malformed) {
            throw new IllegalArgumentException("malformed portable history bundle", malformed);
        }
    }
}
