package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.api.PartitionRead;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A node with encryption at rest serves partition-scoped reads.</b>
 *
 * <h2>What this changes, and why it was off</h2>
 *
 * {@code JdbcPersistenceProvider.lazySnapshotAt} opened with
 * {@code !(codec instanceof BinaryVersionCodec) -> empty}. {@link EncryptingVersionCodec} implements
 * {@code VersionCodec} directly rather than extending the binary codec, and {@code ServerLauncher} installs it
 * whenever {@code vellum.encryption-at-rest} is set — so on such a node there was no lazy snapshot and
 * therefore **no scoped read, ever, for any project at any snapshot interval.** The write path was
 * encryption-aware throughout, which is why the asymmetry survived: the only documented side looked supported.
 *
 * <p>The capability now lives on the interface as {@code VersionCodec.lazySnapshot}, which the encrypting codec
 * answers by decrypting and delegating — the same shape as its {@code decode} and {@code metadataOf}. The store
 * asks the codec instead of naming a class.
 *
 * <h2>Why this adds no class of exposure</h2>
 *
 * What a scoped read retains is plaintext spans over a decrypted blob. That is not new:
 * {@code EncryptingVersionCodec.decode} <em>is</em> the lazy read — it opens the cipher and delegates — so every
 * ordinary resolve on such a node has always decrypted into the same heap and retained <em>more</em> of it.
 * This reads less. A tenant who must keep bytes out of memory altogether still does that with
 * {@code CachingPersistenceProvider}'s per-project opt-out, and {@code invalidateProject}'s part in a PROD-10
 * shred is untouched.
 */
class AnEncryptedNodeServesScopedReadsTest {

    private static final String CONTAINMENT = "releases,contains";
    private static final String FRAGMENTING = "releases";
    private static final LogMessage LOG = new LogMessage("enc", Instant.ofEpochSecond(1), "encrypted");
    private static final int RELEASES = 6;
    private static final int PER_RELEASE = 4;
    private static final int SNAPSHOT_ELEMENTS = 1 + RELEASES * (1 + PER_RELEASE);

    /** The whole point: the deployment that could not scope, now scoping, through a real cipher. */
    @Test
    void anEncryptedStoreServesAScopedRead() {
        Fixture f = encrypted();

        PartitionRead read = f.engine.readPartition(f.projectId, f.head, id("r3-t2")).orElseThrow(
                () -> new AssertionError("an encrypted node served no partition. The blob is sealed on the way "
                        + "in and opened by the codec on the way out; if this is empty the store is asking a "
                        + "class name instead of asking the codec"));

        assertEquals(id("release-3"), read.root(), "asked by a track, answered with its release");
        assertEquals(PER_RELEASE + 1, read.size(), "the release and its four tracks");
        assertEquals(SNAPSHOT_ELEMENTS, read.snapshotElementCount(), "and the whole snapshot's size");
    }

    /**
     * <b>The control, and it is not decoration.</b> Without it the test above would pass just as well against a
     * store that silently stopped encrypting — which is the one way to make this feature work that nobody
     * wants. So the bytes in the row are checked to be ciphertext: neither readable as a snapshot by the plain
     * codec nor containing the plaintext a caller can see through the engine.
     */
    @Test
    void andTheBytesInTheRowAreStillSealed() {
        Fixture f = encrypted();
        // Read straight out of the row rather than through any provider accessor: adding a test seam to
        // production to observe encryption would be a seam with no production caller, which this project
        // sweeps for. SQL is the honest instrument for "what is actually in the column".
        byte[] stored = rowBytes(f);

        assertTrue(new BinaryVersionCodec().lazySnapshot(f.projectId, stored).isEmpty(),
                "the plain codec must make nothing of the stored bytes -- if it can index them, the store is "
                        + "not encrypting and this whole class is testing the unencrypted path");

        String asText = new String(stored, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertFalse(asText.contains("track 2 of release 3"),
                "an attribute value the scoped read returns in plaintext must not be sitting in the row");
        assertNotEquals(0, stored.length);
    }

    /**
     * And the saving survives the cipher, which is the claim a working feature has to make. The spans point into
     * the <em>decrypted</em> blob, so the question is whether the read still avoids materialising the rest of
     * it — asserted at the seam for the reason the H2 and Postgres classes both record.
     */
    @Test
    void theReadStillLeavesTheRestOfTheDecryptedSnapshotUndecoded() {
        Fixture f = encrypted();

        Snapshot snapshot = f.provider.lazySnapshotAt(f.projectId, f.head).orElseThrow();
        BlobBackedProject lazy = (BlobBackedProject) snapshot.stateOwned();
        assertEquals(0, lazy.residentElements(), "a freshly opened and indexed blob holds nothing yet");

        PartitionRead read = com.humanfactor.emf.repository.partition.PartitionReads
                .of(snapshot, f.provider.declarationFingerprint(f.projectId).orElseThrow(), id("r3-t2"))
                .orElseThrow();
        assertEquals(PER_RELEASE + 1, read.size());

        assertEquals(0, lazy.residentElements(),
                "the scoped read decoded the whole project into the overlay. Every assertion about the members "
                        + "would still pass and the saving would be gone -- and on an encrypted node the cost "
                        + "being avoided includes opening the cipher over bytes nobody asked for");
    }

    /** A codec that cannot index its bytes still declines, so the interface default is not a blanket yes. */
    @Test
    void aCodecThatCannotIndexItsBytesStillDeclines() {
        assertTrue(new com.humanfactor.emf.repository.server.codec.JavaSerializationVersionCodec()
                        .lazySnapshot("p", new byte[] {1, 2, 3}).isEmpty(),
                "VersionCodec.lazySnapshot defaults to empty, and a Java-serialized blob is an object graph "
                        + "with no field order to point spans at -- the default is for codecs that genuinely "
                        + "cannot, which is what makes the encrypting codec's override meaningful");
    }

    /**
     * <b>The chain a shipped encrypted node actually serves from: the cache in front of the encrypting store.</b>
     *
     * <p>Every test above drives the <em>bare</em> {@code JdbcPersistenceProvider}. {@code ServerLauncher} wraps
     * every store it builds in {@code CachingProviderFactory.assemble(...)} with {@code vellum.cache.enabled}
     * defaulting to true, so on an encrypted node the provider the engine holds is a
     * {@code CachingPersistenceProvider} over a {@code JdbcPersistenceProvider} carrying an
     * {@link EncryptingVersionCodec}. **That crossing had no test in either direction** — which is the same
     * gap, in the same shape, that {@code TheStandaloneNodeTheLauncherActuallyBuildsTest} was written to close
     * for the in-memory store: a test of a deployment nobody runs.
     *
     * <p>The launcher also hands {@code assemble} the <em>encrypting</em> codec as the weigher, so on such a
     * node the cache sizes entries by ciphertext length. That is checked here only in the sense that the
     * assembly is built the launcher's way; the budget is large enough that weighing cannot change the result.
     *
     * <p>What the cache then holds is a snapshot over the <b>decrypted</b> blob. That is the posture
     * {@code resolving-a-version.md} already describes for the cache under encryption at rest, and the
     * per-project opt-out remains the way to keep a tenant's bytes out of memory.
     */
    @Test
    void theCachedChainOverAnEncryptingStoreAlsoScopes() {
        Fixture f = encrypted();
        CachingProviderFactory.Assembly assembly = CachingProviderFactory.assemble(
                CachingProviderFactory.Settings.defaults(), f.provider, p -> "acme");
        PersistenceProvider cached = assembly.provider();
        VersioningEngine engine = new VersioningEngine(cached, 1);

        PartitionRead read = engine.readPartition(f.projectId, f.head, id("r3-t2")).orElseThrow(
                () -> new AssertionError("the production chain for an encrypted node -- engine over cache over "
                        + "an encrypting store -- served no partition, although the bare store under it does"));
        assertEquals(id("release-3"), read.root());
        assertEquals(PER_RELEASE + 1, read.size());

        // The cache is demonstrably in the path, not merely constructed: a second scoped read of the same
        // version is a hit. Without this the test passes identically with the assembly bypassed, which is the
        // transparency problem Node.cacheStats() exists for.
        long hits = assembly.cache().stats().hits();
        engine.readPartition(f.projectId, f.head, id("r5-t1")).orElseThrow();
        assertTrue(assembly.cache().stats().hits() > hits,
                "the second scoped read must be served from the held blob; equal hit counts mean the cache is "
                        + "correct, constructed, and not in this read path");

        // And the saving survives the cipher AND the cache together, which is the pair neither earlier test
        // covers: the hit hands back a copy of a blob-backed project over decrypted bytes.
        Snapshot hit = ((LazySnapshotReads) cached).lazySnapshotAt(f.projectId, f.head).orElseThrow();
        assertEquals(0, ((BlobBackedProject) hit.stateOwned()).residentElements(),
                "a cache hit on an encrypted node must still hand back an unmaterialised blob-backed copy");
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    private record Fixture(String projectId, JdbcPersistenceProvider provider, VersioningEngine engine,
                           VersionId head) {
    }

    /** An H2-backed store sealing every blob with a real tenant key, declared, at interval 1. */
    private static Fixture encrypted() {
        String projectId = "enc-" + System.nanoTime();
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + projectId + ";DB_CLOSE_DELAY=-1");

        InMemoryTenantKeyring keyring = new InMemoryTenantKeyring().withTenant("acme");
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        provider.withCodec(new EncryptingVersionCodec(new BinaryVersionCodec(), keyring, p -> "acme"));

        VersioningEngine engine = new VersioningEngine(provider, 1);
        engine.share(projectId, catalogue(), LOG);
        provider.setDeclaration(projectId, CONTAINMENT, FRAGMENTING);
        VersionId head = engine.commit(projectId, new ChangePackage(List.of(
                new AttributeOperation(id("r0-t0"), "title", null, "touched")), LOG), LOG).id();
        return new Fixture(projectId, provider, engine, head);
    }

    private static Project catalogue() {
        InMemoryProject project = new InMemoryProject();
        ModelElement catalogue = ModelElement.create(id("catalogue"), "Catalogue");
        project.addElement(catalogue);
        for (int r = 0; r < RELEASES; r++) {
            ModelElementId releaseId = id("release-" + r);
            ModelElement release = ModelElement.create(releaseId, "Release");
            project.addElement(release);
            catalogue.references("releases").add(releaseId);
            for (int t = 0; t < PER_RELEASE; t++) {
                ModelElementId trackId = id("r" + r + "-t" + t);
                ModelElement track = ModelElement.create(trackId, "Track");
                track.setAttribute("title", "track " + t + " of release " + r);
                project.addElement(track);
                release.references("contains").add(trackId);
            }
        }
        return project;
    }

    /** The `data` column as stored, by SQL, so the claim is about the database and not about an accessor. */
    private static byte[] rowBytes(Fixture f) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + f.projectId + ";DB_CLOSE_DELAY=-1");
        try (java.sql.Connection c = ds.getConnection();
             java.sql.PreparedStatement ps =
                     c.prepareStatement("SELECT data FROM versions WHERE project = ? AND id = ?")) {
            ps.setString(1, f.projectId);
            ps.setString(2, f.head.value());
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "the head version has no row, so there is nothing to check for ciphertext");
                return rs.getBytes(1);
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("read the stored blob", e);
        }
    }

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }
}
