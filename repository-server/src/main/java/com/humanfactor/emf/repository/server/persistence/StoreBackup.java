package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.server.codec.IntegrityVerifier;
import com.humanfactor.emf.repository.server.codec.VersionCodec;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.api.backup.IntegrityReport;
import com.humanfactor.emf.repository.api.backup.IntegrityProblem;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Point-in-time backup and restore of a {@link PersistenceProvider} (production-readiness PROD-05). Writes
 * every project's version history and branch heads to a portable archive stream, and reconstructs them into
 * a fresh provider — the disaster-recovery path for the durable store.
 *
 * <p><b>The archive respects the storage codec.</b> Each version is serialized through the same
 * {@link VersionCodec} the store uses, so if that codec is an {@link EncryptingVersionCodec} the archive
 * holds <i>ciphertext</i> — the backup is encrypted at rest under the tenant keys, exactly like the live
 * store. Restoring such an archive therefore needs those tenant keys as well: <b>data and keys are recovered
 * together</b> (the key half is escrow/keyring DR — see {@code crypto/EscrowRecoveryAgent}). Decoding a
 * version whose tenant key is gone fails loudly, which is the same crypto-shred property that makes tenant
 * deletion irreversible.
 *
 * <p><b>What is and isn't captured.</b> The archive captures the append-only durable history (versions +
 * branch heads) and each project's metamodel id (ADR 0008) — the data. It does <i>not</i> capture the
 * fleet-coordination tables (locks, commit tokens, cumulative quota counters): those are operational state a
 * restored node rebuilds or starts fresh on. A restore therefore resets idempotency-token dedup and cumulative
 * quota usage — an accepted RPO caveat documented in the runbook.
 *
 * <p><b>Format compatibility.</b> Archive format 2 appends a nullable metamodel id after each project's branch
 * records; format-1 archives (which predate the id) still restore, with the id left unset — the workbench then
 * falls back to prompting, exactly as it did before the id was persisted.
 */
public final class StoreBackup {

    private static final byte MAGIC_0 = 'V';
    private static final byte MAGIC_1 = 'B';
    // Format 2 (ADR 0008) appends a nullable per-project metamodel id after the branch records. Format 1 archives
    // (no id) still restore — readHeader accepts both, and the id-bearing reads are guarded on the format version.
    private static final byte FORMAT_VERSION = 2;
    private static final byte FORMAT_WITH_METAMODEL = 2;

    private final VersionCodec codec;

    /** Builds a backup tool that serializes versions through {@code codec} — pass the store's own codec. */
    public StoreBackup(VersionCodec codec) {
        this.codec = codec;
    }

    /**
     * Writes a point-in-time archive of every project in {@code store} to {@code out} (not closed here).
     * The store is append-only, so a single pass is a consistent snapshot absent concurrent commits; take
     * the backup on a quiesced node, or accept that projects committed mid-pass reflect their state when
     * read.
     */
    public void backup(PersistenceProvider store, OutputStream out) {
        DataOutputStream d = new DataOutputStream(new BufferedOutputStream(out));
        try {
            d.writeByte(MAGIC_0);
            d.writeByte(MAGIC_1);
            d.writeByte(FORMAT_VERSION);

            List<String> ids = store.projectIds();
            d.writeInt(ids.size());
            for (String projectId : ids) {
                d.writeUTF(projectId);

                List<Version> versions = new ArrayList<>(store.versions(projectId));
                // Sequence order guarantees a parent (strictly lower sequence) is written before its child,
                // so restore can append in-order and every previous() link already resolves.
                versions.sort(Comparator.comparingInt(Version::sequence));
                d.writeInt(versions.size());
                for (Version v : versions) {
                    byte[] bytes = codec.encode(projectId, v);
                    d.writeInt(bytes.length);
                    d.write(bytes);
                }

                List<Branch> branches = store.branches(projectId);
                d.writeInt(branches.size());
                for (Branch b : branches) {
                    d.writeUTF(b.name());
                    d.writeUTF(b.head().value());
                }

                // Format 2: the project's metamodel id (ADR 0008), nullable — a present flag then the id.
                writeNullableUtf(d, store.metamodel(projectId).orElse(null));
            }
            d.flush();
        } catch (IOException e) {
            throw new UncheckedIOException("backup failed", e);
        }
    }

    /**
     * Restores an archive produced by {@link #backup} into {@code into} (expected empty). Decodes each
     * version through the codec — so an {@link EncryptingVersionCodec} needs the tenant keys present, or the
     * decode fails — then rebuilds each project's tree (createProject at the root, append the rest in
     * sequence order) and restores every branch head.
     */
    public void restore(InputStream in, PersistenceProvider into) {
        DataInputStream d = new DataInputStream(new BufferedInputStream(in));
        try {
            byte format = readHeader(d);
            int projectCount = d.readInt();
            for (int i = 0; i < projectCount; i++) {
                String projectId = d.readUTF();
                List<Version> versions = readVersions(d, projectId);
                if (versions.isEmpty()) {
                    throw new PersistenceException("archive project has no versions: " + projectId);
                }
                // Written in sequence order → element 0 is the root (sequence 0, no predecessor).
                into.createProject(projectId, versions.get(0));
                for (int v = 1; v < versions.size(); v++) {
                    into.append(projectId, versions.get(v));
                }
                int branchCount = d.readInt();
                for (int b = 0; b < branchCount; b++) {
                    String name = d.readUTF();
                    VersionId head = VersionId.of(d.readUTF());
                    if (into.branch(projectId, name) == null) {
                        into.addBranch(projectId, new Branch(name, head));
                    } else {
                        into.setBranchHead(projectId, name, head);
                    }
                }
                // Format 2: restore the project's metamodel id (ADR 0008). Absent in format-1 archives → left unset.
                if (format >= FORMAT_WITH_METAMODEL) {
                    String metamodel = readNullableUtf(d);
                    if (metamodel != null) {
                        into.setMetamodel(projectId, metamodel);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("restore failed", e);
        }
    }

    /**
     * Verifies an archive is intact and restorable <i>without</i> mutating any store: decodes every version
     * (proving the bytes are well-formed and, for an encrypting codec, that the tenant keys are present) and
     * checks each project's chain — exactly one root, and every {@code previous()}/{@code mergedFrom()} link
     * resolves within the project. Returns the problems found (empty ⇒ the archive is sound). A decode
     * failure (e.g. a missing key) surfaces as a problem, not an exception, so one bad project doesn't hide
     * the rest.
     */
    public IntegrityReport verify(InputStream in) {
        List<IntegrityProblem> problems = new ArrayList<>();
        DataInputStream d = new DataInputStream(new BufferedInputStream(in));
        try {
            byte format = readHeader(d);
            int projectCount = d.readInt();
            for (int i = 0; i < projectCount; i++) {
                String projectId = d.readUTF();
                int versionCount = d.readInt();
                List<Version> decoded = new ArrayList<>();
                for (int v = 0; v < versionCount; v++) {
                    int len = d.readInt();
                    byte[] bytes = new byte[len];
                    d.readFully(bytes);
                    try {
                        decoded.add(codec.decode(projectId, bytes));
                    } catch (RuntimeException e) {
                        problems.add(new IntegrityProblem(projectId,
                                "version " + v + " failed to decode: " + e.getClass().getSimpleName()
                                        + " (missing tenant key?)"));
                    }
                }
                // Skip branch records for this project.
                int branchCount = d.readInt();
                for (int b = 0; b < branchCount; b++) {
                    d.readUTF();
                    d.readUTF();
                }
                // Format 2: skip the trailing metamodel id (structural only — nothing to verify about it).
                if (format >= FORMAT_WITH_METAMODEL) {
                    readNullableUtf(d);
                }
                problems.addAll(IntegrityVerifier.checkChain(projectId, decoded));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("archive verification failed", e);
        }
        return new IntegrityReport(List.copyOf(problems));
    }

    /** Reads and validates the archive header, returning the format version (1 or 2) so id-bearing reads can guard on it. */
    private static byte readHeader(DataInputStream d) throws IOException {
        byte m0 = d.readByte();
        byte m1 = d.readByte();
        byte ver = d.readByte();
        if (m0 != MAGIC_0 || m1 != MAGIC_1) {
            throw new PersistenceException("not a Vellum store archive (bad magic)");
        }
        if (ver < 1 || ver > FORMAT_VERSION) {
            throw new PersistenceException("unsupported archive format version: " + ver);
        }
        return ver;
    }

    /** Writes a nullable string as a present flag followed by the value (when present) — {@code writeUTF} can't take null. */
    private static void writeNullableUtf(DataOutputStream d, String value) throws IOException {
        d.writeBoolean(value != null);
        if (value != null) {
            d.writeUTF(value);
        }
    }

    /** Reads a nullable string written by {@link #writeNullableUtf}; {@code null} when the present flag is false. */
    private static String readNullableUtf(DataInputStream d) throws IOException {
        return d.readBoolean() ? d.readUTF() : null;
    }

    private List<Version> readVersions(DataInputStream d, String projectId) throws IOException {
        int versionCount = d.readInt();
        List<Version> versions = new ArrayList<>(versionCount);
        for (int v = 0; v < versionCount; v++) {
            int len = d.readInt();
            byte[] bytes = new byte[len];
            d.readFully(bytes);
            versions.add(codec.decode(projectId, bytes));
        }
        return versions;
    }
}
