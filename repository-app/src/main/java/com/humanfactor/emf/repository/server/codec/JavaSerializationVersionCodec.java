package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.server.persistence.PersistenceException;
import com.humanfactor.emf.repository.version.Version;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

/**
 * The default {@link VersionCodec}: plain Java serialization, the format the byte-backed providers
 * have always used (spec §12). Ignores {@code projectId} — the bytes are the same wherever they land.
 */
public final class JavaSerializationVersionCodec implements VersionCodec {

    @Override
    public byte[] encode(String projectId, Version version) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(version);
            }
            return bytes.toByteArray();
        } catch (Exception e) {
            throw new PersistenceException("serialize version", e);
        }
    }

    @Override
    public Version decode(String projectId, byte[] data) {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            return (Version) in.readObject();
        } catch (Exception e) {
            throw new PersistenceException("deserialize version", e);
        }
    }
}
