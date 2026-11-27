package com.humanfactor.emf.repository.it.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * A version's stored digest and its history chain are read from columns, not out of the snapshot it carries
 * (Sonoteca D-1027).
 *
 * <p>Both were read through {@code VersioningEngine.version}, which decodes the whole version, snapshot included,
 * and the blob writes the digest after the snapshot. The root version always carries one, and every kept copy's
 * lineage asks for the root's digest: on a client's 628,146-element library each question took 1.4 s, a resume
 * asked four of them (two for the lineage and two inside {@code update}), and so did every update of a handle
 * whose head was a snapshot. The chain already had a column (D-207); the digest gets {@code state_digest}.
 *
 * <p>What each nested class holds is D-207's three claims, for this column: that it agrees with the blob, that a
 * row written before it still answers right, and that the paths which asked no longer decode.
 */
class ADigestAndAChainAreReadWithoutTheSnapshotTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "test");
    private static int dbSeq;

    @Nested
    class The_digest_column {

        @Test
        void agrees_with_the_blob_on_every_version_with_a_snapshot_and_without() {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            String project = "digests";
            Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, project);

            int withSnapshot = 0;
            for (Version version : all.values()) {
                assertEquals(version.stateDigest(), provider.stateDigestOf(project, version.id()),
                        "the digest of " + version.id());
                withSnapshot += version.hasSnapshot() ? 1 : 0;
            }
            assertTrue(withSnapshot >= 2 && withSnapshot < all.size(),
                    "the premise: versions both with snapshots and without, here " + withSnapshot + " of "
                            + all.size());
        }

        @Test
        void is_written_by_the_insert_that_writes_the_blob() throws SQLException {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            String project = "written";
            Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, project);

            try (Connection c = ds.getConnection(); Statement s = c.createStatement();
                 java.sql.ResultSet rs = s.executeQuery("SELECT id, state_digest FROM versions")) {
                int rows = 0;
                while (rs.next()) {
                    Version version = all.get(VersionId.of(rs.getString(1)));
                    assertEquals(version.stateDigest(), rs.getString(2), "the column of " + version.id());
                    rows++;
                }
                assertEquals(all.size(), rows);
            }
        }

        @Test
        void answers_with_every_blob_unreadable() throws SQLException {
            // The counting proxy below sees calls made on the provider, and a provider falling back to its blob
            // calls its own version(), which no proxy sees. So this asks with the blobs destroyed: a column that
            // answers reads no blob, and any fallback to one fails loudly instead of quietly decoding.
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            String project = "unreadable";
            Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, project);
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE versions SET data = X'00'");
            }
            assertThrows(RuntimeException.class, () -> provider.version(project, all.keySet().iterator().next()),
                    "the premise: no blob can be decoded now");

            for (Version version : all.values()) {
                assertEquals(version.stateDigest(), provider.stateDigestOf(project, version.id()),
                        "the digest of " + version.id() + ", snapshot or not, from the columns alone");
                assertEquals(version.historyChain(), provider.headerOf(project, version.id()).historyChain(),
                        "and its chain");
            }
        }

        @Test
        void and_an_absent_version_is_refused_rather_than_answered_null() {
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(freshDatabase());
            new RepositoryService(provider).share("absent", bookProject(), LOG);

            assertThrows(IllegalArgumentException.class,
                    () -> provider.stateDigestOf("absent", VersionId.of("v99")));
        }
    }

    @Nested
    class A_row_written_before_the_column_existed {

        @Test
        void still_reads_the_digest_out_of_the_blob() throws SQLException {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            String project = "upgraded";
            Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, project);
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE versions SET state_digest = NULL");
            }

            for (Version version : all.values()) {
                assertEquals(version.stateDigest(), provider.stateDigestOf(project, version.id()),
                        "the digest of " + version.id() + " out of the blob");
            }
        }

        @Test
        void and_so_does_a_row_from_before_has_snapshot_too() throws SQLException {
            // A row from before V11 has neither column, and a null has_snapshot must not read as "no snapshot".
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            String project = "older";
            Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, project);
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE versions SET state_digest = NULL, has_snapshot = NULL");
            }

            for (Version version : all.values()) {
                assertEquals(version.stateDigest(), provider.stateDigestOf(project, version.id()),
                        "the digest of " + version.id());
            }
        }
    }

    @Nested
    class What_a_resume_asks {

        @Test
        void the_lineage_and_an_update_decode_no_version() {
            AtomicInteger versionReads = new AtomicInteger();
            PersistenceProvider provider = counting(new JdbcPersistenceProvider(freshDatabase()), versionReads);
            RepositoryService service = new RepositoryService(provider);
            String project = "resumed";
            VersionId root = service.share(project, bookProject(), LOG).id();
            VersionId next = service.commit(project, Branch.DEFAULT, root, setTitle("t"), LOG, "a").id();
            versionReads.set(0);

            String digest = service.storedDigest(project, root);
            String chain = service.historyChain(project, root);
            service.update(project, Branch.DEFAULT, next);
            String none = service.storedDigest(project, next);

            assertNotNull(digest, "the premise: the root carries a snapshot, and so a digest");
            assertNotNull(chain);
            assertNull(none, "the premise: the commit after it carries no snapshot");
            assertEquals(0, versionReads.get(),
                    "a lineage and an update read two fields each, and decode nothing, snapshot or not");
        }

        @Test
        void and_the_answers_are_the_ones_the_whole_version_gives() {
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(freshDatabase());
            RepositoryService service = new RepositoryService(provider);
            String project = "same";
            VersionId root = service.share(project, bookProject(), LOG).id();
            VersionId next = service.commit(project, Branch.DEFAULT, root, setTitle("t"), LOG, "a").id();

            for (VersionId id : List.of(root, next)) {
                Version whole = provider.version(project, id);
                assertEquals(whole.stateDigest(), service.storedDigest(project, id), "digest of " + id);
                assertEquals(whole.historyChain(), service.historyChain(project, id), "chain of " + id);
            }
            assertNull(service.storedDigest(project, next), "a version with no snapshot stores no digest");
        }
    }

    // ---- fixtures ------------------------------------------------------------------------------------------

    /** The root and five commits, with the engine told to snapshot every second version. */
    private static Map<VersionId, Version> aHistoryWithSnapshotsEveryOtherVersion(
            JdbcPersistenceProvider provider, String project) {
        VersioningEngine engine = new VersioningEngine(provider, 2);
        engine.share(project, bookProject(), LOG);
        for (int i = 0; i < 5; i++) {
            engine.commit(project, Branch.DEFAULT, setTitle("t" + i), LOG);
        }
        Map<VersionId, Version> all = new LinkedHashMap<>();
        for (Version v : provider.versions(project)) {
            all.put(v.id(), v);
        }
        return all;
    }

    /** A provider that counts its whole-version reads, as {@code VersionHeaderReadsNoProjectTest}'s does. */
    private static PersistenceProvider counting(PersistenceProvider real, AtomicInteger versionReads) {
        return (PersistenceProvider) Proxy.newProxyInstance(
                PersistenceProvider.class.getClassLoader(),
                new Class<?>[] {PersistenceProvider.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("version") && args != null && args.length == 2) {
                        versionReads.incrementAndGet();
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException thrownByTheProvider) {
                        throw thrownByTheProvider.getCause();
                    }
                });
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:digest-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private static InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(BOOK, "Book"));
        return p;
    }

    private static ChangePackage setTitle(String value) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, value)), LOG);
    }
}
