package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * The journal beside a replica's base snapshot: each entry is one move of the base, recorded as the operations that
 * made it. The base at version {@code H} is the checkpoint in {@code state.snap} with every entry from its version up
 * to {@code H} applied in order.
 *
 * <h2>Why a journal</h2>
 * Staging a copy of the base before every move of the log costs the size of the model on every sync, and the copy is
 * model work: on a 628,146-element live model that was about 1.1 s of a frozen window and a 124 MB forced write per
 * commit or update (design ledger, 2026-12-09). An entry costs what the sync changed. The full snapshot is rewritten
 * only now and then — at open, once the journal is worth folding in — where nothing is live and the base being
 * written is the neutral one just rebuilt.
 *
 * <h2>The format</h2>
 * Each entry is framed as {@code [len][crc32(len, payload)][payload]}, integers big-endian, and read as the longest
 * valid prefix: the first torn or corrupt entry ends the journal, as in the pending log. The payload is the move's
 * {@code from} and {@code to} versions, the commit token and batch digest the log was moved with — so the last entry
 * can repair a damaged stamp, as a staged snapshot can — and the delta's operations in {@code WireCodec}'s binary form.
 *
 * <h2>The chain</h2>
 * Entries are read as a chain from the checkpoint's version: an entry belongs to it when its {@code from} is where
 * the chain has got to. Entries before the chain starts are left over from before the last checkpoint — a crash
 * between writing a checkpoint and truncating the journal — and are skipped. An entry that does not continue the
 * chain ends it, because a gap is a base nobody can rebuild.
 */
final class SnapshotJournal {

    static final String FILE = "state.journal";
    private static final int HEAD = 2 * Integer.BYTES;

    private SnapshotJournal() {
    }

    /** One move of the base, as read back. The delta is decoded on demand: most readers want only the versions. */
    record Entry(VersionId from, VersionId to, String token, int digest, byte[] payload, long start, long end) {

        List<AbstractOperation> delta() {
            try {
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
                skipHeader(in);
                int count = in.readInt();
                List<AbstractOperation> ops = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    byte[] bytes = new byte[in.readInt()];
                    in.readFully(bytes);
                    ops.add(WireCodec.decodeOpBinary(bytes));
                }
                return ops;
            } catch (IOException e) {
                throw new IllegalStateException("a journal entry that passed its checksum did not decode", e);
            }
        }
    }

    /** The longest valid prefix of the journal in {@code dir}; empty when there is none. */
    static List<Entry> read(Path dir) throws IOException {
        Path file = dir.resolve(FILE);
        List<Entry> entries = new ArrayList<>();
        if (!Files.exists(file)) {
            return entries;
        }
        byte[] bytes = Files.readAllBytes(file);
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        int pos = 0;
        while (pos + HEAD <= bytes.length) {
            int len = buf.getInt(pos);
            int crc = buf.getInt(pos + Integer.BYTES);
            if (len < 0 || pos + HEAD + len > bytes.length) {
                break; // torn
            }
            byte[] payload = java.util.Arrays.copyOfRange(bytes, pos + HEAD, pos + HEAD + len);
            if (crc32(len, payload) != crc) {
                break; // the right length, the wrong contents
            }
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
            VersionId from = VersionId.of(in.readUTF());
            VersionId to = VersionId.of(in.readUTF());
            boolean hasToken = in.readBoolean();
            String token = in.readUTF();
            int digest = in.readInt();
            entries.add(new Entry(from, to, hasToken ? token : null, digest, payload, pos, pos + HEAD + len));
            pos += HEAD + len;
        }
        return entries;
    }

    /** The entries that continue the chain from {@code checkpoint}, in order; see the class javadoc. */
    static List<Entry> chainFrom(VersionId checkpoint, List<Entry> entries) {
        List<Entry> chain = new ArrayList<>();
        VersionId at = checkpoint;
        for (Entry entry : entries) {
            if (entry.from().equals(at)) {
                chain.add(entry);
                at = entry.to();
            } else if (!chain.isEmpty()) {
                break; // a gap: nothing after it can be rebuilt
            }
            // else: left over from before the checkpoint
        }
        return chain;
    }

    /**
     * Writes one entry at {@code at} — where the valid prefix ends, which the caller knows — forces it, and returns
     * where the journal now ends. Written over whatever followed rather than after it, so a torn tail is replaced and
     * never sits in front of a good entry; the file is cut at the new end for the same reason.
     */
    static long append(Path dir, long at, VersionId from, VersionId to, List<AbstractOperation> delta, String token,
                       int digest) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeUTF(from.value());
        out.writeUTF(to.value());
        out.writeBoolean(token != null);
        out.writeUTF(token == null ? "" : token);
        out.writeInt(digest);
        out.writeInt(delta.size());
        for (AbstractOperation op : delta) {
            byte[] encoded = WireCodec.encodeOpBinary(op);
            out.writeInt(encoded.length);
            out.write(encoded);
        }
        out.flush();
        byte[] payload = bytes.toByteArray();
        ByteBuffer framed = ByteBuffer.allocate(HEAD + payload.length);
        framed.putInt(payload.length).putInt(crc32(payload.length, payload)).put(payload).flip();
        try (FileChannel channel = FileChannel.open(dir.resolve(FILE), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE)) {
            long end = at;
            while (framed.hasRemaining()) {
                end += channel.write(framed, end);
            }
            channel.truncate(end);
            channel.force(true);
            return end;
        }
    }

    /** Cuts the journal back to {@code size} bytes and forces it; a no-op when it is already that short. */
    static void truncate(Path dir, long size) throws IOException {
        Path file = dir.resolve(FILE);
        if (!Files.exists(file) || Files.size(file) <= size) {
            return;
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.truncate(size);
            channel.force(true);
        }
    }

    static long size(Path dir) throws IOException {
        Path file = dir.resolve(FILE);
        return Files.exists(file) ? Files.size(file) : 0;
    }

    private static void skipHeader(DataInputStream in) throws IOException {
        in.readUTF();
        in.readUTF();
        in.readBoolean();
        in.readUTF();
        in.readInt();
    }

    private static int crc32(int length, byte[] payload) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(ByteBuffer.allocate(Integer.BYTES).putInt(length).array());
        crc.update(payload);
        return (int) crc.getValue();
    }
}
