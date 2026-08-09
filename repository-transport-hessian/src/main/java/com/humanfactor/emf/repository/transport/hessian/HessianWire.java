package com.humanfactor.emf.repository.transport.hessian;

import com.humanfactor.emf.repository.transport.TransportException;
import com.caucho.hessian.io.Hessian2Input;
import com.caucho.hessian.io.Hessian2Output;
import com.caucho.hessian.io.SerializerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Hessian-2 encode/decode of the neutral wire values (maps, lists, strings, numbers, booleans) that
 * {@link WireCodec} produces — the binary counterpart of {@link Json} for the transport. Every read
 * goes through the {@link HessianTypeAllowlist} guard's {@link SerializerFactory}, so a hostile
 * stream can never construct an unlisted class.
 */
public final class HessianWire {

    /** MIME type for the Hessian request/response bodies. */
    public static final String CONTENT_TYPE = "application/x-hessian";

    private HessianWire() {
    }

    public static byte[] encode(Object value, SerializerFactory factory) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        write(buffer, value, factory);
        return buffer.toByteArray();
    }

    static void write(OutputStream out, Object value, SerializerFactory factory) {
        Hessian2Output hessian = new Hessian2Output(out);
        hessian.setSerializerFactory(factory);
        try {
            hessian.writeObject(value);
            hessian.flushBuffer();
        } catch (IOException e) {
            throw new TransportException("cannot write Hessian payload", e);
        }
    }

    public static Object decode(byte[] bytes, SerializerFactory factory) {
        return read(new java.io.ByteArrayInputStream(bytes), factory);
    }

    public static Object read(InputStream in, SerializerFactory factory) {
        Hessian2Input hessian = new Hessian2Input(in);
        hessian.setSerializerFactory(factory);
        try {
            return hessian.readObject();
        } catch (IOException e) {
            throw new TransportException("cannot read Hessian payload", e);
        }
    }
}
