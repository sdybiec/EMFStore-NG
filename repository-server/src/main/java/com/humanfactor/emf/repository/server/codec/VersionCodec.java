package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Version;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Turns a {@link Version} into the bytes a byte-backed {@link PersistenceProvider} stores, and back
 * (spec §12, §14.5). The default is {@link JavaSerializationVersionCodec} (plaintext Java
 * serialization); {@link EncryptingVersionCodec} decorates any codec to seal those bytes per tenant,
 * so encryption at rest slots in at the storage boundary without the versioning engine knowing.
 *
 * <p>The {@code projectId} is passed to both directions so a codec can key its behaviour on the
 * project (and thus the tenant) whose bytes it is handling.
 */
public interface VersionCodec {

    /** Encodes {@code version} of {@code projectId} into storage bytes. */
    byte[] encode(String projectId, Version version);

    /**
     * Writes what {@link #encode} would return, straight to {@code out}, without building the array.
     *
     * <p>Byte-for-byte the same bytes. The array is the problem: a version that carries a snapshot carries the
     * whole project, and {@code encode} used to materialise it <b>three times over</b> — a {@code ByteArrayOutputStream} whose
     * doubling needs the old buffer and the new one at once, then {@code toByteArray}'s exact copy while that
     * buffer is still live, then a full copy to append four checksum bytes. A first import of a 44,400-file
     * music library died of {@code OutOfMemoryError} in {@code ByteArrayOutputStream.ensureCapacity} at
     * 151 MB of a ~160 MB blob, with two whole projects (324 MB and 310 MB) live in outer frames of the same
     * commit (D-210).
     *
     * <p>{@code encode} is now built on this, which removes the third copy; the remaining two are the growing
     * buffer and {@code toByteArray}, and removing those needs a sink that is not an array.
     *
     * <p><b>No store streams into a JDBC blob, and that is a measured refusal rather than unfinished work
     * (D-210).</b> It was built: {@code versions.data} as a {@code BINARY LARGE OBJECT} and
     * {@code createBlob} plus this method, measured at 400 MB written and read on a 256 MB heap where the
     * {@code BYTEA} column dies. Then {@code ForcingFilesystemDurabilityTest}, swept wider, found it losing
     * <b>acknowledged commits</b> under a power cut — reproducibly non-zero with the LOB and zero without it
     * on the same sweep, because H2 stores a LOB outside the row and the two do not recover to one point. An
     * out-of-memory traded for silent data loss is not a trade, so the column stayed a {@code BYTEA}. This
     * method remains because the copy it removes is real and because a sink that is durable <em>and</em>
     * streaming is the shape any eventual fix will want.
     *
     * <p>The default writes the array, which is correct and is what every caller used to get; a codec whose
     * format is a single forward pass should override it. A codec that cannot — one that seals or compresses
     * the finished bytes as a unit — should leave this alone and say so.
     */
    default void encodeTo(OutputStream out, String projectId, Version version) throws IOException {
        out.write(encode(projectId, version));
    }

    /** Decodes bytes produced by {@link #encode(String, Version)} back into a {@link Version}. */
    Version decode(String projectId, byte[] data);

    /**
     * {@link #decode}, counting the elements it reads into {@code counter} as it goes (S-09, T-14.45).
     *
     * <p>A denominator and a running total for whoever is waiting on a large checkout. The measurement that
     * asked for this found the decode to be 53–72% of a 25-second open on a 503,497-element project, linear at
     * 28–33 µs an element — and found the cheap alternative refuted: counting rows or bytes at the
     * {@code DataSource} would have measured the 1.4–2.0% that is H2 and produced a bar finishing in half a
     * second.
     *
     * <p>The default ignores the counter and calls {@link #decode}, which is right for a codec that cannot do
     * better: a blob format with no element count up front has no honest denominator to give, and
     * {@code WorkCounter.NONE}'s own note argues why a guess is worse than silence. So reporting is a capability
     * a codec opts into, not one every codec has to fake — the same arrangement {@link #decodeMaterialised} and
     * {@link #metadataOf} already use, and for the same reason: it is on the interface rather than something a
     * caller discovers with {@code instanceof}.
     */
    default Version decode(String projectId, byte[] data,
                           com.humanfactor.emf.repository.progress.WorkCounter counter) {
        return decode(projectId, data);
    }

    /**
     * The same version, with its snapshot <b>materialised as a resident graph</b> rather than read through the
     * stored bytes.
     *
     * <h2>Why a second decode exists, when the first one is supposed to be the cheap one</h2>
     *
     * <p>{@link #decode} hands back a snapshot over the blob where the format allows it (ADR 0017 §5.2), which
     * is what the snapshot cache wants: the entry then retains the bytes rather than the graph decoded from
     * them. Two callers need the opposite, and neither is a preference:
     *
     * <ul>
     *   <li><b>A pending format migration.</b> A blob-backed project reads the <em>old</em> bytes and the
     *       copy-forward encode writes unchanged elements out of them verbatim, so re-encoding one to upgrade
     *       its row would carry the old framing into the new blob. The store therefore materialises when it is
     *       about to rewrite, which is the rule {@code lazySnapshotAt} already states for the same reason.</li>
     *   <li><b>The eager opt-out.</b> {@code JdbcPersistenceProvider.withEagerSnapshotReads()} is documented as
     *       the way back if something downstream turns out to depend on the old implementation. A switch that
     *       left this path lazy would not be that, so it reaches both.</li>
     * </ul>
     *
     * <p>The default is {@link #decode}, which is correct for every codec that materialises anyway — a codec
     * with no lazy read has nothing to opt out of.
     */
    default Version decodeMaterialised(String projectId, byte[] data) {
        return decode(projectId, data);
    }

    /**
     * The same version with its snapshot left out, for a caller that wants many versions at once.
     *
     * <p>A history listing is the one of those, and it exhausted a heap: every version it returned carried
     * whatever project that version had stored, which on a large library is hundreds of megabytes each.
     *
     * <p>The default is {@link #decode}, which is right for a codec that cannot do better and costs only time.
     * <b>A wrapping codec must override it and delegate</b>, or the format underneath loses the ability — which
     * is why this is on the interface rather than something a caller discovers with {@code instanceof}.
     */
    default Version metadataOf(String projectId, byte[] data) {
        return decode(projectId, data);
    }

    /**
     * A version's change package, read from a <b>prefix</b> of its stored bytes and stopping before any snapshot.
     *
     * <p>{@link #metadataOf} leaves the snapshot out of what it <em>returns</em>; this leaves the snapshot out of
     * what is <em>read</em>. The difference is the whole point. A metadata read takes an array, so the bytes have
     * already crossed the storage boundary — on a 44,000-track library one import commit's blob is 285 MB and a
     * history listing fetched every one of them — and the binary format puts the history chain behind the
     * snapshot, so getting to the end of the blob means walking all 855,734 of its elements. Both costs are paid
     * to answer a question about a log message and a set of operations, which sit in the first few kilobytes.
     *
     * <p>So this takes a {@link InputStream} and never reads past the change package. A store whose column is
     * out of line (H2's {@code BLOB}) streams, and the snapshot's bytes stay on disk. Everything else a listing
     * needs — the id, branch, sequence, links and chain — is in the header columns {@code headerOf} reads, which
     * is why what comes back here is the change package alone and not a {@code Version} with holes in it.
     *
     * <p><b>Empty means "not from these bytes", and is never a claim that the version has no changes.</b> The
     * default returns empty, which is correct for every codec that cannot do this and leaves the caller on the
     * whole-array path it was always on. A codec that seals or compresses the finished bytes — {@link
     * EncryptingVersionCodec} — must <em>not</em> override it: it cannot read a prefix of its own output without
     * decrypting all of it, and delegating would hand the inner codec ciphertext. A legacy Java-serialized blob
     * is empty for the same reason, since its layout is an object graph's and has no field order to stop in.
     *
     * <p>The stream is the caller's to close; this reads from it and nothing more.
     */
    default java.util.Optional<com.humanfactor.emf.repository.change.ChangePackage> changePackageOf(
            String projectId, java.io.InputStream data) throws IOException {
        return java.util.Optional.empty();
    }

    /**
     * The snapshot {@code data} carries, indexed rather than decoded — or empty when this codec cannot produce
     * one from these bytes.
     *
     * <p><b>Why this is on the interface rather than a type check at the store.</b>
     * {@code JdbcPersistenceProvider.lazySnapshotAt} used to open with
     * {@code !(codec instanceof BinaryVersionCodec) -> empty}. That is a true statement about which codec holds
     * the span-walking code and a false one about which codecs can answer: {@link EncryptingVersionCodec}
     * decrypts and delegates, so it can answer perfectly well, and the type check made partition-scoped reads
     * **unavailable on every node with {@code vellum.encryption-at-rest}** — silently, for every project, at
     * every snapshot interval. The write path was encryption-aware throughout (the assignment reaches the
     * encoder through that decorator's {@code sizeOf}/{@code encodeTo}), so the feature looked supported from
     * the only side anyone had documented.
     *
     * <p>Asking the codec is the same probe idiom {@code PartitionScopedReads} and {@code LazySnapshotReads}
     * use at the layer above: a capability is declared by whoever has it, not inferred from a class name.
     *
     * <p><b>The default is empty, and that is a trap this interface now has a guard for.</b> A decorator that
     * forgets to override this compiles and answers "cannot", which is exactly the silent, total,
     * whole-deployment failure described above — so {@code EncryptingCodecDelegationTest} refuses any
     * {@code VersionCodec} method the encrypting decorator does not declare. The default exists for codecs that
     * genuinely cannot: a Java-serialized blob is an object graph with no field order to point spans at.
     *
     * <p>A caller holding the result holds {@code data} with it, which is the trade {@code BlobBackedProject}
     * exists to make. On an encrypting codec what it holds is <b>plaintext</b>, and that is not a new exposure:
     * {@link #decode} on such a codec already decrypts and returns the same blob-backed project, so an ordinary
     * resolve has always left this plaintext in the same heap, in a larger form. This reads less of it.
     */
    default java.util.Optional<com.humanfactor.emf.repository.version.Snapshot> lazySnapshot(
            String projectId, byte[] data) {
        return java.util.Optional.empty();
    }

    /**
     * The branch {@code data}'s version was committed on, without building the {@link Version}.
     *
     * <p>For callers that need one field of a version's identity and nothing else. The default decodes the
     * whole blob, which is correct and is what every caller used to do; a codec whose format puts the branch
     * in its header should override it, because the whole blob can be a complete copy of the project.
     *
     * <p><b>This is not a micro-optimisation.</b> {@code VersioningEngine.prepareSnapshot} asks for the base
     * version solely to compare its branch against the one being committed to, and a version that carries a
     * snapshot carries the entire project state. So the cost of every commit was proportional to the size of
     * the whole repository, and a first import of a 44,400-file music library died of
     * {@code OutOfMemoryError} inside {@code readProject} on its ninth commit — decoding megabytes to read a
     * string that sits in the first few bytes.
     */
    default String branchOf(String projectId, byte[] data) {
        return decode(projectId, data).branch();
    }

    /**
     * Read-repair predicate: whether {@code data} — bytes this codec produced, possibly by an older generation
     * of it — is in a superseded on-disk form that {@link #encode} would now write differently, so a byte-backed
     * {@link PersistenceProvider} can upgrade the row in place as it reads it. The default is {@code false}: a
     * codec with one stable format has nothing to migrate. Detection runs on every read, so an override must be
     * cheap (a header sniff); a codec that cannot decide without expensive work — e.g. decrypting to see the
     * format sealed inside — should stay {@code false} and rely on the batch re-encode pass instead.
     */
    default boolean shouldReencode(String projectId, byte[] data) {
        return false;
    }

    /**
     * How many bytes {@link #encode} would return, <b>without building them</b>.
     *
     * <h2>Why this exists</h2>
     * {@code CachingPersistenceProvider} weighed every version it cached by calling {@code encode(...).length}
     * — a whole blob materialised, on every cache miss, to produce a {@code long}. Measured, that encode
     * allocates about <b>8.1× the blob's own size</b> (a growing buffer whose doublings copy, plus
     * {@code toByteArray}'s exact copy), so on a 300 MB snapshot it is some 2.4 GB of transient heap for a
     * number. It is the same shape as every other finding on this path: a whole representation built to answer
     * a small question about it.
     *
     * <p>The count is <b>exact rather than estimated</b>, because it comes from {@link #encodeTo} — the same
     * writer {@code encode} uses — pointed at a sink that keeps nothing. A size that could disagree with the
     * blob would be worse than the cost it saves, since the cache's eviction arithmetic rests on it.
     */
    default long sizeOf(String projectId, Version version) throws IOException {
        CountingSink counting = new CountingSink();
        // Silenced for the work counter, and this is not a detail. The insert path runs this writer TWICE --
        // once here to size the buffer, once in `encodeTo` to fill it -- and `BinaryVersionCodec.writeProject`
        // reports the elements it encodes to whatever counter is ambient. Both passes reporting against one
        // denominator is a bar that reaches 200%, which is the kind of dishonesty the whole seam exists to
        // refuse. So the sizing pass reports nothing and the writing pass reports everything.
        //
        // The cost of that choice, stated rather than hidden: a bar sits still through the sizing pass and then
        // runs to completion through the write, so it starts late. The alternative was a denominator of twice
        // the element count, which would have been a number nobody could check against the project.
        //
        // `enter` restores the prior counter rather than clearing it, so an outer share stays reported after
        // this returns.
        try (com.humanfactor.emf.repository.progress.CurrentWork.Scope quiet =
                     com.humanfactor.emf.repository.progress.CurrentWork.enter(
                             com.humanfactor.emf.repository.progress.WorkCounter.NONE)) {
            encodeTo(counting, projectId, version);
        }
        return counting.written();
    }

    /** A sink that keeps nothing and counts what passes. See {@link #sizeOf}. */
    final class CountingSink extends java.io.OutputStream {

        private long written;

        long written() {
            return written;
        }

        @Override
        public void write(int b) {
            written++;
        }

        @Override
        public void write(byte[] b, int off, int len) {
            written += len;
        }
    }
}
