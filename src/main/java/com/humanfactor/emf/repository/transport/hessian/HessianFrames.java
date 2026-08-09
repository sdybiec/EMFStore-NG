package com.humanfactor.emf.repository.transport.hessian;

import com.caucho.hessian.io.SerializerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Length-prefixed Hessian framing for the hybrid transport's streaming paths: each frame is a
 * 4-byte big-endian length followed by one self-contained Hessian-2 object (a {@link WireCodec}
 * neutral map). Framing lets a large payload be written and read <em>one bounded frame at a time</em>
 * — the header, then one operation per frame — instead of one giant serialized graph, which is the
 * whole point of streaming. Reading stops at a clean end-of-stream.
 */
public final class HessianFrames {

    private HessianFrames() {
    }

    /** Encodes {@code value} as a standalone length-prefixed frame — for lazy {@code BodyPublishers}. */
    public static byte[] frame(Object value, SerializerFactory factory) {
        byte[] body = HessianWire.encode(value, factory);
        byte[] framed = new byte[4 + body.length];
        framed[0] = (byte) (body.length >>> 24);
        framed[1] = (byte) (body.length >>> 16);
        framed[2] = (byte) (body.length >>> 8);
        framed[3] = (byte) body.length;
        System.arraycopy(body, 0, framed, 4, body.length);
        return framed;
    }

    public static void writeFrame(OutputStream out, Object value, SerializerFactory factory) throws IOException {
        out.write(frame(value, factory));
    }

    /** Reads the next frame, or {@code null} at a clean end-of-stream. */
    public static Object readFrame(InputStream in, SerializerFactory factory) throws IOException {
        byte[] length = in.readNBytes(4);
        if (length.length == 0) {
            return null; // clean EOF between frames
        }
        if (length.length < 4) {
            throw new IOException("truncated frame length");
        }
        int size = ((length[0] & 0xFF) << 24) | ((length[1] & 0xFF) << 16)
                | ((length[2] & 0xFF) << 8) | (length[3] & 0xFF);
        byte[] body = in.readNBytes(size);
        if (body.length < size) {
            throw new IOException("truncated frame body: expected " + size + " got " + body.length);
        }
        return HessianWire.decode(body, factory);
    }
}
