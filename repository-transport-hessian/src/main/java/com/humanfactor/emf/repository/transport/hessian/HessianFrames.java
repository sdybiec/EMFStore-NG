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
 *
 * <h2>The frame ceiling</h2>
 * A length prefix read from the wire is a number a hostile peer chose, and until this transport was adopted
 * nothing checked it: {@link #readFrame(InputStream, SerializerFactory)} took the declared size and read that
 * many bytes. One four-byte prefix could therefore ask a node to accumulate up to 2 GiB, which is the classic
 * shape of the bug and cost nothing to send.
 *
 * <p>That was survivable only while nothing mounted these routes. It is exactly the guard
 * {@code VellumHessianServlet} spells out for the RPC route — "a skeleton deserialises the whole argument graph
 * before it invokes anything… there is no later place for this check" — and framing needs it per frame, since
 * the point of a frame is that it is bounded. So a declared length over the ceiling is refused <b>before</b> the
 * body is read rather than after, and {@link #DEFAULT_MAX_FRAME_BYTES} bounds one operation, not one payload:
 * the request as a whole is still capped by the caller's own {@code CappedInputStream}.
 */
public final class HessianFrames {

    /**
     * The largest single frame this codec will read: 16 MiB.
     *
     * <p>Sized against what a frame holds rather than against the request ceiling. A frame is one operation (or
     * one small header), and the port's 256 MiB body ceiling is the wrong bound for that — it would admit a
     * single operation sixteen times larger than any real one while claiming to be a limit. An attachment that
     * genuinely is that big travels as a blob, on the JSON port's streaming blob route, not inside an operation.
     */
    public static final int DEFAULT_MAX_FRAME_BYTES = 16 * 1024 * 1024;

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

    /** Reads the next frame under {@link #DEFAULT_MAX_FRAME_BYTES}, or {@code null} at a clean end-of-stream. */
    public static Object readFrame(InputStream in, SerializerFactory factory) throws IOException {
        return readFrame(in, factory, DEFAULT_MAX_FRAME_BYTES);
    }

    /**
     * Reads the next frame, or {@code null} at a clean end-of-stream, refusing one that declares more than
     * {@code maxFrameBytes}.
     *
     * <p>The refusal is made on the declared length, before a byte of the body is read, because after the read
     * the memory has already been spent — which is the whole of the protection. A negative length (a prefix with
     * its high bit set) is refused by the same comparison rather than reaching {@code readNBytes}, where it would
     * surface as an unrelated {@code IllegalArgumentException} about a negative parameter.
     */
    public static Object readFrame(InputStream in, SerializerFactory factory, int maxFrameBytes) throws IOException {
        byte[] length = in.readNBytes(4);
        if (length.length == 0) {
            return null; // clean EOF between frames
        }
        if (length.length < 4) {
            throw new IOException("truncated frame length");
        }
        int size = ((length[0] & 0xFF) << 24) | ((length[1] & 0xFF) << 16)
                | ((length[2] & 0xFF) << 8) | (length[3] & 0xFF);
        if (size < 0 || size > maxFrameBytes) {
            throw new IOException("frame declares " + Integer.toUnsignedString(size) + " bytes, over the "
                    + maxFrameBytes + "-byte frame limit");
        }
        byte[] body = in.readNBytes(size);
        if (body.length < size) {
            throw new IOException("truncated frame body: expected " + size + " got " + body.length);
        }
        return HessianWire.decode(body, factory);
    }
}
