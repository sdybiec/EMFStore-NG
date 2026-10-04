package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.BlobBuffer;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.List;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>How the version blob reaches a {@code BYTEA} column, measured against real H2 (D-219).</b>
 *
 * <p>This class exists because D-216 did not. That entry changed {@code insertVersion} from
 * {@code setBytes(array)} to {@code setBinaryStream(stream, length)}, reported the change as removing two
 * copies, and was tested only by {@code TheBlobIsHandedOverWithoutCopyingItTest} — which compares bytes and
 * counts growths against a {@code ByteArrayOutputStream}, and never starts a database. A client's 44,400-file
 * import then died in a 2 GB heap, and MAT on the dump put 1,281,231,208 bytes (63.47%) on the import thread
 * inside {@code IOUtils.readBytesAndClose} called from {@code insertVersion}: a 743 MB {@code Snapshot}, this
 * buffer's 195 MB, and a 134 MB {@code ByteArrayOutputStream} that was reading the blob <em>back</em>, with a
 * further 266 MB in H2's background writer.
 *
 * <h2>Two errors, and only one of them was in the code</h2>
 *
 * <p>The code error: {@code data} is a {@code BYTEA}, which H2 maps to {@code BINARY VARYING}. Handed a stream
 * for that column, H2 spools it into LOB storage and then reads the whole LOB back to build the
 * {@code VARBINARY} value, so "handing it over without copying" produced a disk round trip and an extra full
 * copy. {@link #a_stream_for_the_same_column_costs_four_times_as_much} is the arm that proves it, and it is the
 * assertion D-216 needed and did not have.
 *
 * <p>The method error, which is the one worth remembering: <b>D-216 measured bytes allocated and the symptom
 * was peak residency.</b> Those are different quantities and only one of them exhausts a heap. The improvement
 * it reported — 8.1× to 4.7× of the blob in allocation — was real, and beside the point. D-213's own lesson,
 * one entry earlier, was to measure the thing the symptom turns on.
 *
 * <h2>Why allocation is nevertheless the instrument here</h2>
 *
 * <p>Because for this particular defect the two move together and allocation is the one that can be measured
 * exactly. {@code getThreadAllocatedBytes} is a counter, not a sample: the figures below repeat to the byte.
 * Peak heap cannot be asserted without a sampling agent, and a test that tried would be flaky in the direction
 * that reports success. What makes the proxy sound is the counter-arm: the array path allocates the blob and
 * 8 KB more, so the headroom between 1.00× and 4.14× is not a tolerance, it is a different algorithm.
 */
class TheBlobGoesInAsAnArrayTest {

    /** Enough elements for a multi-megabyte blob, few enough to stay an ordinary unit test. */
    private static final int ELEMENTS = 20_000;

    /** The larger size, where H2 leaves the LOB spool in the file rather than compacting it away. */
    private static final int ELEMENTS_BIG = 60_000;

    private final BinaryVersionCodec codec = new BinaryVersionCodec();
    private final LogMessage log = new LogMessage("importer", Instant.EPOCH, "import");

    @Test
    void the_production_insert_puts_the_blob_in_the_store_once(@TempDir Path dir) throws Exception {
        // The production path, measured by what it leaves on disk, which is the signal that needs no window.
        // A LOB is written into the store *as well as* the row, so the stream path produces a file three times
        // the blob; an array produces one the size of the blob.
        Version version = snapshotVersion(ELEMENTS_BIG);
        long blob = codec.sizeOf("p", version);

        Path db = dir.resolve("production");
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(store(dir, "production"));
        provider.append("p", version);
        shutdown(dir, "production");
        long file = Files.size(Path.of(db.toAbsolutePath() + ".mv.db"));

        assertTrue(file < blob * 1.5,
                "append should put the blob in the store once; the store is " + file + " for a " + blob
                        + "-byte blob (" + String.format("%.2f", file / (double) blob) + "x). Above 2x means "
                        + "the blob went through H2's LOB storage on the way to the row.");
    }

    @Test
    void a_stream_for_the_same_column_costs_four_times_as_much(@TempDir Path dir) throws Exception {
        // The counter-arm, and the whole reason the bounds here mean anything. This is D-216's code against
        // the same table and the same blob, measured in the same window as the array beside it: if H2 handled
        // a stream for a BINARY VARYING column the way D-216 assumed, the two would cost the same and this
        // assertion would be the one that is wrong.
        //
        // Both arms are hand-rolled rather than going through the provider, and deliberately: the window has
        // to be the statement alone. Measuring `append` instead puts the encode inside the window -- it
        // allocates about 2.9x the blob by itself, on either path -- and 5.5x against 8x is a margin too thin
        // to be a guard. The first draft of this test measured `append` and failed at 5.53x; the fixture was
        // right and the window was wrong, which is the same shape of error D-216 made one tier up.
        Version version = snapshotVersion(ELEMENTS);
        long blob = codec.sizeOf("p", version);
        byte[] array = encoded(version);

        long viaArray = allocatedByTheStatement(dir, "arm-array", ps -> ps.setBytes(3, array));
        long viaStream = allocatedByTheStatement(dir, "arm-stream",
                ps -> ps.setBinaryStream(3, new ByteArrayInputStream(array), array.length));

        assertTrue(viaArray < blob * 2,
                "an array costs the blob and little else; allocated " + viaArray + " for a " + blob
                        + "-byte blob (" + String.format("%.2f", viaArray / (double) blob) + "x)");
        assertTrue(viaStream > viaArray * 3,
                "a stream spools to a LOB and reads it back, so it should cost several times what an array "
                        + "does -- if this ever stops being true, H2 has changed and the array path is no "
                        + "longer the only safe one; array=" + viaArray + " stream=" + viaStream + " ("
                        + String.format("%.2f", viaStream / (double) viaArray) + "x)");
    }

    @Test
    void the_bytes_come_back_exactly(@TempDir Path dir) throws Exception {
        // The point of all of the above is a blob that decodes, so this reads it back through the provider
        // rather than trusting that a cheaper insert is still a correct one.
        Version version = snapshotVersion(ELEMENTS);
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(store(dir, "roundtrip"));
        provider.append("p", version);

        Version back = provider.version("p", VersionId.of("v1"));

        assertEquals(version.id(), back.id());
        assertEquals(version.sequence(), back.sequence());
        assertEquals(version.historyChain(), back.historyChain());
        int survived = 0;
        for (ModelElementId ignored : back.snapshot().state().elementIds()) {
            survived++;
        }
        assertEquals(ELEMENTS, survived, "every element of the snapshot survives the round trip");
        assertEquals(codec.sizeOf("p", version), codec.sizeOf("p", back),
                "and re-encoding what came back produces the same number of bytes");
    }

    @Test
    void a_buffer_that_is_not_exactly_full_refuses_to_hand_over_its_array() {
        // Why array() is guarded rather than trusting the caller. A padded buffer handed to setBytes stores
        // trailing zeros, and a blob with zeros appended still decodes -- decode reads the fields it expects
        // and stops. The damage would be silent and the symptom would be a digest that drifted.
        BlobBuffer roomy = new BlobBuffer(1_024);
        roomy.write(new byte[] {1, 2, 3}, 0, 3);

        IllegalStateException refused = assertThrows(IllegalStateException.class, roomy::array);
        assertTrue(refused.getMessage().contains("3 of 1024"), refused.getMessage());

        BlobBuffer exact = new BlobBuffer(3);
        exact.write(new byte[] {1, 2, 3}, 0, 3);
        assertEquals(3, exact.array().length, "an exactly-full buffer hands over its own array");
    }

    // ------------------------------------------------------------------------------------ the fixture

    /** A version carrying a whole-project snapshot, which is what every Nth commit writes. */
    private Version snapshotVersion(int elements) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            ModelElement element = ModelElement.create(ModelElementId.fromString("e" + i), "Track");
            element.setAttribute("title", "A reasonably long track title number " + i + " with some padding");
            element.setAttribute("artist", "Some Artist With A Longish Name " + (i % 997));
            element.setAttribute("album", "An Album Title That Is Also Long " + (i % 331));
            project.addElement(element);
        }
        return new Version(VersionId.of("v1"), "main", 1, null, null,
                new ChangePackage(List.of(), log), Snapshot.of(project, "digest"), "chain");
    }

    private byte[] encoded(Version version) throws IOException {
        BlobBuffer blob = new BlobBuffer((int) codec.sizeOf("p", version));
        codec.encodeTo(blob, "p", version);
        return blob.array();
    }

    private JdbcDataSource store(Path dir, String name) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:" + dir.resolve(name).toAbsolutePath() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    /** Closes the store so nothing measured off disk is still sitting in a write buffer. */
    private void shutdown(Path dir, String name) throws Exception {
        try (Connection c = store(dir, name).getConnection()) {
            c.createStatement().execute("SHUTDOWN");
        }
    }

    /** What one INSERT allocates on this thread, with everything else outside the window. */
    private long allocatedByTheStatement(Path dir, String name, Binding binding) throws Exception {
        try (Connection c = store(dir, name).getConnection()) {
            createVersionsTable(c);
            long before = allocated();
            insert(c, binding);
            long cost = allocated() - before;
            c.createStatement().execute("SHUTDOWN");
            return cost;
        }
    }

    private void createVersionsTable(Connection c) throws Exception {
        c.createStatement().execute(
                "CREATE TABLE IF NOT EXISTS versions (project VARCHAR, id VARCHAR, data BYTEA, seq BIGINT, "
                        + "branch VARCHAR, prev VARCHAR, merged_from VARCHAR, history_chain VARCHAR)");
    }

    /** The production INSERT, with only the way the blob is bound left to the caller. */
    private void insert(Connection c, Binding binding) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO versions (project, id, data, seq, branch, prev, merged_from, history_chain) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, "p");
            ps.setString(2, "v1");
            binding.bind(ps);
            ps.setLong(4, 1);
            ps.setString(5, "main");
            ps.setString(6, null);
            ps.setString(7, null);
            ps.setString(8, "chain");
            ps.executeUpdate();
        }
    }

    /**
     * What this thread has allocated, whether or not it survived.
     *
     * <p>A counter rather than a sample, which is what makes a bound of 2× an assertion rather than a hope:
     * the same fixture reports the same number to the byte across runs.
     */
    private static long allocated() {
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        return threads.getThreadAllocatedBytes(Thread.currentThread().getId());
    }

    private interface Binding {
        void bind(PreparedStatement ps) throws Exception;
    }
}
