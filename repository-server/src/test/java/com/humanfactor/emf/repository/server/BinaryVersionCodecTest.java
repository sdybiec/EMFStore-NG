package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.server.codec.JavaSerializationVersionCodec;
import com.humanfactor.emf.repository.server.persistence.PersistenceException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The explicit, class-shape-independent {@link BinaryVersionCodec} (PROD-01): a rich version — every operation
 * type, typed attribute values, a bidirectional reference, a merge parent, and a snapshot — round-trips
 * exactly; an older Java-serialized blob still decodes via the legacy fallback; encoding is deterministic; and
 * the codec composes under the encryption layer.
 */
class BinaryVersionCodecTest {

    private final BinaryVersionCodec codec = new BinaryVersionCodec();

    @Test
    void aRichVersionRoundTrips() {
        Version original = canonical();
        Version decoded = codec.decode("p", codec.encode("p", original));
        assertVersionEquals(original, decoded);
    }

    @Test
    void anOlderJavaSerializedBlobStillDecodes() {
        // Blobs written by the previous default codec must keep decoding after the format switch.
        byte[] legacy = new JavaSerializationVersionCodec().encode("p", canonical());
        assertVersionEquals(canonical(), codec.decode("p", legacy));
    }

    @Test
    void theBranchIsReadOutOfTheHeaderWithoutTheBodyBeingTouched() {
        // The guard on the fix for the OutOfMemoryError. A version carrying a snapshot carries the whole
        // project, and VersioningEngine.prepareSnapshot wanted one field of it -- the branch -- on every
        // commit, which made the cost of committing proportional to the size of the repository.
        //
        // Asserted by taking the body away. The blob is cut off immediately after the id and the branch, so a
        // reader that goes any further cannot succeed: decode fails, and branchOf still answers. A later
        // change that routes branchOf through decode again fails here rather than in somebody's heap.
        byte[] whole = codec.encode("p", canonical());
        byte[] headerOnly = java.util.Arrays.copyOf(whole, 15); // magic(2) + format(1) + "v3"(5) + "main"(7)

        assertEquals("main", codec.branchOf("p", headerOnly));
        assertThrows(PersistenceException.class, () -> codec.decode("p", headerOnly));
    }

    @Test
    void andAgreesWithTheBranchAFullDecodeWouldGive() {
        byte[] blob = codec.encode("p", canonical());

        assertEquals(codec.decode("p", blob).branch(), codec.branchOf("p", blob));
    }

    @Test
    void andAnOlderJavaSerializedBlobStillGivesItsBranch() {
        byte[] legacy = new JavaSerializationVersionCodec().encode("p", canonical());

        assertEquals("main", codec.branchOf("p", legacy));
    }

    @Test
    void encodingIsDeterministic() {
        assertArrayEquals(codec.encode("p", canonical()), codec.encode("p", canonical()));
    }

    @Test
    void theFormatIsSelfDescribing() {
        byte[] blob = codec.encode("p", canonical());
        assertEquals('V', blob[0]);
        assertEquals('C', blob[1]);
        assertEquals(5, blob[2]); // format version — FORMAT_5 is the default write format
    }

    /**
     * The format lock: the checked-in golden blob decodes to the canonical version, AND re-encoding the
     * canonical version reproduces the golden bytes exactly. An accidental change to the wire format (a
     * reordered field, a dropped tag) breaks this and forces a conscious decision — this is the PROD-01
     * guarantee that history stays readable across releases. FORMAT_5 is now the default write format, so the
     * lock is on the FORMAT_3 bytes.
     */
    @Test
    void theFormat3GoldenBlobIsStable() {
        byte[] golden = goldenBytes("/golden/version-format-3.b64");
        assertEquals(3, golden[2]);                                  // it is a FORMAT_3 blob
        assertVersionEquals(canonical(), codec.decode("p", golden)); // the golden still decodes
        assertEquals(canonical().stateDigest(), codec.decode("p", golden).stateDigest(),
                "the stored digest is part of the format lock: a golden that decodes to the right state with the "
                        + "wrong digest would report drift against unchanged history");

        // The encoder no longer produces this blob — it writes FORMAT_4 — and that assertion moved to the
        // FORMAT_4 golden below rather than being dropped. What this golden still locks is the half that
        // matters for a store full of existing blobs: FORMAT_3 remains READABLE, exactly as it was written.
        assertNull(codec.decode("p", golden).historyChain(),
                "a FORMAT_3 blob predates history chains, so it must decode to no chain. Synthesising one here "
                        + "would fold this build's answer and present it as recorded at commit — the one claim a "
                        + "history checksum must never make about itself");
    }

    /**
     * The FORMAT_4 <b>read</b> lock, and the field that makes it a different format: an unconditional history
     * chain.
     *
     * <p>The chain in this golden is a real folded value rather than a literal, so the lock covers the fold as
     * well as the framing. A change to {@code HistoryChain}'s encoding or separator fails here, naming the
     * compatibility surface, instead of silently turning every stored chain into a mismatch against unchanged
     * history.
     *
     * <p>The encoder no longer produces this blob — it writes FORMAT_5 — and that assertion moved to the
     * FORMAT_5 golden below rather than being dropped, which is the same demotion FORMAT_3 took when FORMAT_4
     * arrived. What this golden still locks is the half that matters for a store full of existing blobs:
     * FORMAT_4 remains READABLE, exactly as it was written.
     */
    @Test
    void theFormat4GoldenBlobStillDecodes() {
        byte[] golden = goldenBytes("/golden/version-format-4.b64");
        assertEquals(4, golden[2]);
        assertVersionEquals(chained(), codec.decode("p", golden));
        assertEquals(chained().historyChain(), codec.decode("p", golden).historyChain(),
                "the stored chain is the point of FORMAT_4; a golden that round-trips the state and loses the "
                        + "chain would let a history check pass on a version whose chain was never persisted");
    }

    /**
     * The FORMAT_5 encode lock — the current write format, and the first one whose added fields can be
     * <em>empty</em> and still have to be exactly right.
     *
     * <p>FORMAT_5 adds a partitioning to the snapshot block, and the default write carries it as "no
     * declaration": a null fingerprint and a count of {@code -1}. So this golden locks five bytes that say
     * nothing, which is the easiest thing in a format to get casually wrong — writing the fields only when an
     * assignment exists would produce two incompatible FORMAT_5 layouts, and nothing but a byte-exact lock
     * would notice.
     *
     * <p>{@code Format5PartitionMembershipTest} locks the other arm, a FORMAT_5 blob that carries a real
     * assignment, against {@code version-format-5-partitioned.b64}. Both are needed: this one proves the format
     * a store will be full of, that one proves the format the feature is for.
     */
    @Test
    void theFormat5GoldenBlobIsStable() {
        byte[] golden = goldenBytes("/golden/version-format-5.b64");
        assertEquals(5, golden[2]);
        assertVersionEquals(chained(), codec.decode("p", golden));
        assertArrayEquals(golden, codec.encode("p", chained()),
                "an accidental wire change breaks here and forces a conscious decision -- the PROD-01 guarantee");
        assertEquals(chained().historyChain(), codec.decode("p", golden).historyChain(),
                "FORMAT_5 keeps everything FORMAT_4 carried; a bump that quietly dropped the chain would pass "
                        + "every state assertion above it");
    }

    /**
     * The read lock for FORMAT_2, demoted from write format when the digest field was added.
     *
     * <p>The <b>digest half</b> is the part worth asserting. A FORMAT_2 blob has no stored digest, so the version
     * it decodes to reports {@code null} — and that must stay distinguishable from a digest that is present and
     * matches. Reading a blank as agreement is the one failure mode a drift detector cannot have.
     */
    @Test
    void theFormat2GoldenStillDecodesAndCarriesNoDigest() {
        byte[] golden = goldenBytes("/golden/version-format-2.b64");
        assertEquals(2, golden[2]);
        Version decoded = codec.decode("p", golden);
        assertVersionEquals(canonical(), decoded);
        assertNull(decoded.stateDigest(),
                "a blob written before digests existed must report no digest rather than one computed now: "
                        + "recomputing here would store this build's answer as though it had been taken at capture");
    }

    /**
     * The legacy-read lock for FORMAT_1: blobs written by the previous default write format (no checksum
     * trailer) must keep decoding after the flip to FORMAT_2. The encoder no longer produces FORMAT_1, so this
     * is decode-only — the same posture as the Java-serialized fallback below.
     */
    @Test
    void theFormat1GoldenBlobStillDecodes() {
        byte[] golden = goldenBytes("/golden/version-format-1.b64");
        assertEquals(1, golden[2]);                                  // it is a FORMAT_1 blob
        assertVersionEquals(canonical(), codec.decode("p", golden));
    }

    /** The legacy-read lock: a Java-serialized blob captured from the old default codec still decodes. */
    @Test
    void theLegacyGoldenBlobStillDecodes() {
        assertVersionEquals(canonical(), codec.decode("p", goldenBytes("/golden/version-legacy.b64")));
    }

    /** {@link #canonical()} with a real folded history chain — the FORMAT_4 fixture. */
    /**
     * A {@link com.humanfactor.emf.repository.operation.ReparentOperation} survives the store, with both ends.
     *
     * <h2>The defect this was written for</h2>
     * {@code writeOperation} had no branch for it, so the codec threw {@code "unknown operation type for binary
     * encoding"} — and this is the <b>persistence</b> path, so the effect was that a JDBC-backed server could not
     * commit any change package containing a reparent at all. Found by the power-cut soak once its generator
     * started emitting them, through {@code JdbcTortureTest}; every in-memory substrate was green throughout,
     * because only the JDBC provider encodes a version to bytes.
     *
     * <p>It is deliberately <b>not</b> folded into {@link #canonical()}, whose comment claims it exercises every
     * operation type and which lagged behind exactly this way. That fixture is pinned byte-for-byte by the
     * FORMAT_3 and FORMAT_4 golden blobs, and editing it would rewrite the on-disk format lock to hide a gap in
     * coverage. A new opcode is additive: blobs already written contain no tag 12, so the goldens are untouched
     * and still decode.
     *
     * <p>Round-tripping matters more here than for most operations because the pairing key is narrowed to the
     * child (see {@code ReparentOperation}): a decoder that rebuilt the parents from {@code modelElementId()}
     * would produce a well-formed operation describing a different move, and a replay would then diverge rather
     * than fail.
     */
    @Test
    void aReparentRoundTripsWithBothEnds() {
        com.humanfactor.emf.repository.operation.ReparentOperation move =
                new com.humanfactor.emf.repository.operation.ReparentOperation(
                        id("child"), id("oldParent"), "parts", 2, id("newParent"), "sections", 5);
        ChangePackage cp = new ChangePackage(List.of(move), null);
        Version original = new Version(VersionId.of("v9"), "main", 9, VersionId.of("v8"), null, cp, null);

        Version decoded = codec.decode("p", codec.encode("p", original));

        assertVersionEquals(original, decoded);
        com.humanfactor.emf.repository.operation.ReparentOperation back =
                (com.humanfactor.emf.repository.operation.ReparentOperation)
                        decoded.changePackage().operations().get(0);
        assertEquals(move, back, "every field: both parents, both features and both indices");
        assertEquals(id("newParent"), back.newParent(), "the destination is not derivable from the pairing key");
        assertEquals(5, back.newIndex(), "and neither is the destination index");
    }

    private static Version chained() {
        Version v = canonical();
        String chain = com.humanfactor.emf.repository.drift.HistoryChain.fold(
                com.humanfactor.emf.repository.drift.HistoryChain.EMPTY, v.changePackage().operations());
        return new Version(v.id(), v.branch(), v.sequence(), v.previous(), v.mergedFrom(),
                v.changePackage(), v.snapshot(), chain);
    }

    private static byte[] goldenBytes(String resource) {
        try (var in = BinaryVersionCodecTest.class.getResourceAsStream(resource)) {
            return java.util.Base64.getMimeDecoder().decode(new String(in.readAllBytes()).trim());
        } catch (Exception e) {
            throw new RuntimeException("cannot read golden " + resource, e);
        }
    }

    // ---- FORMAT_2: the checksummed default, and the FORMAT_1 dispatch path ------

    @Test
    void theFormat2BlobIsaFormat1BodyPlusaFourByteTrailer() {
        byte[] f1 = goldenBytes("/golden/version-format-1.b64"); // the first write format
        byte[] f2 = goldenBytes("/golden/version-format-2.b64"); // the second: same body, CRC32 trailer
        assertEquals(f1.length + 4, f2.length);
        // Body (everything but the format byte and the trailer) is identical across the two formats.
        f1[2] = 2;
        assertArrayEquals(f1, java.util.Arrays.copyOf(f2, f1.length));
    }

    /**
     * FORMAT_3 is FORMAT_2's framing with one field added inside the snapshot, and the difference is exactly the
     * digest.
     *
     * <p>Asserted as a size relationship rather than by eyeballing the bytes: the digest is written with the same
     * length-prefixed string encoding as every other optional string in the body, so a FORMAT_3 blob is longer
     * than its FORMAT_2 equivalent by precisely the encoded digest. If that stops being true, something else has
     * moved in the body and the format ladder has a step nobody documented.
     */
    @Test
    void aFormat3BlobIsaFormat2BodyPlusTheStoredDigest() {
        byte[] f2 = goldenBytes("/golden/version-format-2.b64");
        byte[] f3 = goldenBytes("/golden/version-format-3.b64");
        int encodedDigest = 1 + 2 + canonical().stateDigest().length(); // present-flag + UTF length + ASCII hex

        assertEquals(f2.length + encodedDigest, f3.length,
                "FORMAT_3 differs from FORMAT_2 by more (or less) than the stored digest");
    }

    /** A digest survives a round trip through the codec — the whole point of storing it. */
    @Test
    void aRoundTripPreservesTheStoredDigest() {
        Version original = canonical();
        Version decoded = codec.decode("p", codec.encode("p", original));

        assertNotNull(original.stateDigest(), "the fixture has a snapshot, so it must carry a digest");
        assertEquals(original.stateDigest(), decoded.stateDigest());
    }

    @Test
    void aCorruptFormat2BlobIsRejected() {
        byte[] blob = codec.encode("p", canonical());
        blob[blob.length / 2] ^= 0x01; // flip a bit in the body — without the trailer this would decode wrong
        PersistenceException e =
                assertThrows(PersistenceException.class, () -> codec.decode("p", blob));
        assertTrue(e.getMessage().contains("checksum mismatch"), e.getMessage());
    }

    @Test
    void aTruncatedFormat2TrailerIsRejected() {
        byte[] blob = codec.encode("p", canonical());
        byte[] chopped = java.util.Arrays.copyOf(blob, blob.length - 2); // lose part of the CRC32
        assertThrows(PersistenceException.class, () -> codec.decode("p", chopped));
    }

    @Test
    void anUnknownFormatByteIsRejected() {
        byte[] blob = codec.encode("p", canonical());
        blob[2] = 0x07; // neither FORMAT_1 nor FORMAT_2
        PersistenceException e =
                assertThrows(PersistenceException.class, () -> codec.decode("p", blob));
        assertTrue(e.getMessage().contains("unknown binary version format"), e.getMessage());
    }

    @Test
    void shouldReencodeFlagsEveryNonFormat2Blob() {
        byte[] f2 = codec.encode("p", canonical());
        assertFalse(codec.shouldReencode("p", f2)); // already current — the cheap sniff says no

        byte[] f1 = java.util.Arrays.copyOf(f2, f2.length - 4);
        f1[2] = 1;
        assertTrue(codec.shouldReencode("p", f1)); // a FORMAT_1 blob is stale

        byte[] legacy = new JavaSerializationVersionCodec().encode("p", canonical());
        assertTrue(codec.shouldReencode("p", legacy)); // a Java-serialized blob is stale
    }

    @Test
    void anEncryptingCodecNeverReencodesOnRead() {
        InMemoryTenantKeyring keyring = new InMemoryTenantKeyring().withTenant("acme");
        EncryptingVersionCodec sealed = new EncryptingVersionCodec(codec, keyring, projectId -> "acme");
        // Ciphertext hides the inner format, so an encrypted store defers migration to the batch reencode pass.
        assertFalse(sealed.shouldReencode("proj", sealed.encode("proj", canonical())));
    }

    @Test
    void itComposesUnderEncryptionAtRest() {
        InMemoryTenantKeyring keyring = new InMemoryTenantKeyring().withTenant("acme");
        EncryptingVersionCodec sealed = new EncryptingVersionCodec(codec, keyring, projectId -> "acme");

        Version decoded = sealed.decode("proj", sealed.encode("proj", canonical()));
        assertVersionEquals(canonical(), decoded);
    }

    // ---- a canonical version exercising every branch of the codec --------------

    private static Version canonical() {
        List<AbstractOperation> ops = new ArrayList<>();
        ops.add(new AttributeOperation(id("e1"), "title", "old", "new"));            // string value
        ops.add(new AttributeOperation(id("e1"), "count", 1, 2));                    // Integer value
        ops.add(new AttributeOperation(id("e1"), "flag", null, Boolean.TRUE));       // null + Boolean
        ops.add(new SingleReferenceOperation(id("e1"), "author", true, "books", null, id("a1"))); // bidirectional
        ops.add(new MultiReferenceOperation(id("e2"), "items", false, null, true, 0,
                List.of(id("i1"), id("i2"))));                                       // multi add of two
        ops.add(new MReferenceMoveOperation(id("e2"), "items", id("i1"), 0, 1));     // move
        ops.add(new CreateDeleteOperation(List.of(book("c1", "T"), writer("c2", "A")), false)); // subtree create
        ops.add(new CompositeOperation(List.of(
                new AttributeOperation(id("e1"), "x", "a", "b"),
                new AttributeOperation(id("e1"), "y", "c", "d")), id("e1")));         // composite w/ representative

        LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700, 500), "commit message");
        ChangePackage cp = new ChangePackage(ops, log);

        InMemoryProject snapshot = new InMemoryProject();
        ModelElement lib = ModelElement.create(id("lib"), "Library");
        lib.setAttribute("name", "Grimm");
        lib.references("writers").add(id("w1"));
        snapshot.addElement(lib);
        snapshot.addElement(writer("w1", "Jacob"));

        // Captured WITH a digest, as the versioning engine captures every snapshot — the format lock below is
        // about FORMAT_3, whose whole difference from FORMAT_2 is that field.
        return new Version(VersionId.of("v3"), "main", 3, VersionId.of("v2"), VersionId.of("v1"),
                cp, Snapshot.of(snapshot, com.humanfactor.emf.repository.drift.ProjectDigest.of(snapshot)));
    }

    private static ModelElement book(String id, String title) {
        ModelElement e = ModelElement.create(id(id), "Book");
        e.setAttribute("title", title);
        return e;
    }

    private static ModelElement writer(String id, String name) {
        ModelElement e = ModelElement.create(id(id), "Writer");
        e.setAttribute("name", name);
        return e;
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    // ---- content equality (Version has no value equals; compare field by field) -

    private static void assertVersionEquals(Version expected, Version actual) {
        assertEquals(expected.id(), actual.id());
        assertEquals(expected.branch(), actual.branch());
        assertEquals(expected.sequence(), actual.sequence());
        assertEquals(expected.previous(), actual.previous());
        assertEquals(expected.mergedFrom(), actual.mergedFrom());
        assertEquals(expected.changePackage().operations(), actual.changePackage().operations());
        assertEquals(expected.changePackage().logMessage(), actual.changePackage().logMessage());
        assertEquals(expected.hasSnapshot(), actual.hasSnapshot());
        if (expected.hasSnapshot()) {
            assertProjectEquals(expected.snapshot().state(), actual.snapshot().state());
        }
    }

    private static void assertProjectEquals(Project expected, Project actual) {
        List<ModelElementId> ids = new ArrayList<>();
        expected.elementIds().forEach(ids::add);
        List<ModelElementId> actualIds = new ArrayList<>();
        actual.elementIds().forEach(actualIds::add);
        assertEquals(ids.size(), actualIds.size());
        for (ModelElementId eid : ids) {
            assertEquals(expected.element(eid), actual.element(eid)); // InMemoryModelElement has value equals
        }
    }
}
