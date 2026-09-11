package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.codec.JavaSerializationVersionCodec;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/** Validates the §12 persistence extension point: the engine runs unchanged over JDBC. */
class JdbcPersistenceProviderTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "m");

    private VersioningEngine engine;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:repository-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        engine = new VersioningEngine(new JdbcPersistenceProvider(ds), 5);
    }

    private InMemoryProject initial() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage setTitle(Object oldV, Object newV) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", oldV, newV)), log);
    }

    private Object title(Project p) {
        return p.element(book).getAttribute("title");
    }

    @Test
    void recordsAndReadsBackTheProjectMetamodelId() {
        engine.share("proj", initial(), log);
        assertTrue(engine.provider().metamodel("proj").isEmpty()); // none recorded (exercises the V3 migration column)

        engine.provider().setMetamodel("proj", "http://example.org/library");
        assertEquals("http://example.org/library", engine.provider().metamodel("proj").orElse(null));

        engine.provider().setMetamodel("proj", null); // clear
        assertTrue(engine.provider().metamodel("proj").isEmpty());
    }

    @Test
    void reencodeMigratesLegacyBlobsToTheBinaryFormat() throws Exception {
        // A store seeded by the previous default codec (Java serialization).
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:migrate-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        JdbcPersistenceProvider legacy = new JdbcPersistenceProvider(ds).withCodec(new JavaSerializationVersionCodec());
        VersioningEngine legacyEngine = new VersioningEngine(legacy, 5);
        legacyEngine.share(P, initial(), log);
        legacyEngine.commit(P, setTitle(null, "A"), log);
        assertEquals(0xAC, firstByte(ds) & 0xFF); // Java-serialization stream magic

        // A provider on the new default (binary) migrates every version in place.
        JdbcPersistenceProvider migrated = new JdbcPersistenceProvider(ds); // BinaryVersionCodec default
        int rewritten = migrated.reencode(P);

        assertEquals(2, rewritten);                       // v0 + v1
        assertEquals('V', firstByte(ds));                 // now the binary format header
        // ...and the migrated store still reads correctly.
        VersioningEngine migratedEngine = new VersioningEngine(migrated, 5);
        assertEquals("A", title(migratedEngine.resolve(P, migratedEngine.requireBranch(P, Branch.DEFAULT).head())));
    }

    @Test
    void reencodeOnReadUpgradesaFormat1BlobInPlace() throws Exception {
        JdbcDataSource ds = freshDb("onread");
        new VersioningEngine(new JdbcPersistenceProvider(ds), 5).share(P, initial(), log); // v0 as FORMAT_2
        plantFormat1(ds, "v0");
        assertEquals(1, dataOf(ds, "v0")[2]); // now a FORMAT_1 blob

        // Without opting in, a read leaves the on-disk format untouched.
        new JdbcPersistenceProvider(ds).version(P, VersionId.of("v0"));
        assertEquals(1, dataOf(ds, "v0")[2]);

        // With opt-in, the read upgrades the row in place — and still returns the same version.
        Version v = new JdbcPersistenceProvider(ds).withReencodeOnRead().version(P, VersionId.of("v0"));
        assertEquals("v0", v.id().value());
        assertEquals(3, dataOf(ds, "v0")[2]); // upgraded to the current write format
    }

    @Test
    void reencodeOnReadUpgradesEveryBlobOnaFullHistoryRead() throws Exception {
        JdbcDataSource ds = freshDb("onread-all");
        VersioningEngine e = new VersioningEngine(new JdbcPersistenceProvider(ds), 5);
        e.share(P, initial(), log);
        e.commit(P, setTitle(null, "A"), log);
        plantFormat1(ds, "v0");
        plantFormat1(ds, "v1");

        List<Version> all = new JdbcPersistenceProvider(ds).withReencodeOnRead().versions(P);

        assertEquals(2, all.size());
        assertEquals(3, dataOf(ds, "v0")[2]);
        assertEquals(3, dataOf(ds, "v1")[2]);
    }

    private static JdbcDataSource freshDb(String tag) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + tag + "-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    /** Rewrites a stored blob into the equivalent FORMAT_1 (drop the CRC32 trailer, set the format byte). */
    private static void plantFormat1(JdbcDataSource ds, String id) throws Exception {
        byte[] f2 = dataOf(ds, id);
        byte[] f1 = java.util.Arrays.copyOf(f2, f2.length - 4);
        f1[2] = 1;
        try (var c = ds.getConnection();
             var ps = c.prepareStatement("UPDATE versions SET data = ? WHERE project = ? AND id = ?")) {
            ps.setBytes(1, f1);
            ps.setString(2, P);
            ps.setString(3, id);
            ps.executeUpdate();
        }
    }

    private static byte[] dataOf(JdbcDataSource ds, String id) throws Exception {
        try (var c = ds.getConnection();
             var ps = c.prepareStatement("SELECT data FROM versions WHERE project = ? AND id = ?")) {
            ps.setString(1, P);
            ps.setString(2, id);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getBytes(1);
            }
        }
    }

    private static byte firstByte(JdbcDataSource ds) throws Exception {
        try (var c = ds.getConnection();
             var ps = c.prepareStatement("SELECT data FROM versions WHERE project = ? AND id = 'v0'")) {
            ps.setString(1, P);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getBytes(1)[0];
            }
        }
    }

    @Test
    void shareCommitResolveOverJdbc() {
        engine.share(P, initial(), log);
        Version v1 = engine.commit(P, setTitle(null, "A"), log);
        Version v2 = engine.commit(P, setTitle("A", "B"), log);

        assertEquals("A", title(engine.resolve(P, v1.id())));
        assertEquals("B", title(engine.resolve(P, v2.id())));
        assertEquals(List.of("v0", "v1", "v2"),
                engine.history(P, Branch.DEFAULT).stream().map(v -> v.id().value()).toList());
    }

    @Test
    void snapshotSpacingAndBranchingOverJdbc() {
        engine.share(P, initial(), log);
        Object prev = null;
        Version last = null;
        for (int i = 1; i <= 6; i++) {
            String v = "t" + i;
            last = engine.commit(P, setTitle(prev, v), log);
            prev = v;
        }
        assertEquals("t6", title(engine.resolve(P, last.id()))); // replays from the v5 snapshot

        Version v1 = engine.history(P, Branch.DEFAULT).get(1);
        engine.createBranch(P, v1.id(), "feature");
        Version ff = engine.commit(P, "feature", setTitle("t1", "F"), log);
        assertEquals("F", title(engine.resolve(P, ff.id())));
        assertTrue(ff.hasSnapshot()); // branch point snapshotted, persisted and reloaded
    }
}
