package com.humanfactor.emf.repository.signing;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.ObjectOutputStream;

/**
 * The canonical bytes a commit signature covers (spec §14.5): the change package <em>plus its context</em> —
 * the project, branch and base version it was authored against. Binding the context means a signature can't be
 * replayed onto a different base, branch, or project, and any edit to the operations changes the bytes and
 * breaks the signature. Strings are length-delimited and the change package is length-prefixed, so the
 * encoding is unambiguous and deterministic.
 */
final class CanonicalCommit {

    private CanonicalCommit() {
    }

    static byte[] bytes(String projectId, String branch, VersionId base, ChangePackage change) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(out);
            data.writeUTF(projectId);
            data.writeUTF(branch);
            data.writeUTF(base.value());
            byte[] serializedChange = serialize(change);
            data.writeInt(serializedChange.length);
            data.write(serializedChange);
            data.flush();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("canonicalize commit", e);
        }
    }

    private static byte[] serialize(ChangePackage change) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(change);
        }
        return bytes.toByteArray();
    }
}
