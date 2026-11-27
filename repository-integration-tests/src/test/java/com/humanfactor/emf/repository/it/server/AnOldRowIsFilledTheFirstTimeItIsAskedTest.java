package com.humanfactor.emf.repository.it.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionHeader;
import com.humanfactor.emf.repository.version.VersionId;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

/**
 * A row an older build wrote is decoded once, the first time a one-field question cannot be answered from its
 * columns, and its columns are filled from that decode (Sonoteca D-1034).
 *
 * <p>Every column's note said such a row pays the decode "once, and stops as soon as it is rewritten", and none of
 * them was ever rewritten: the INSERT is the only statement that sets them, and the read-repair rewrites the blob
 * alone. So on a store upgraded across V16 the root's digest came out of the snapshot on every question for good,
 * and the root is what every kept copy's lineage asks about.
 *
 * <p>The proof is the one D-1028 found counting cannot give: after the first question every blob is destroyed,
 * so a row the fill did not reach fails loudly instead of quietly decoding again.
 */
class AnOldRowIsFilledTheFirstTimeItIsAskedTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "test");
    private static int dbSeq;

    /** Every column a build before D-207 did not write, so the oldest row there is. */
    private static final String BEFORE_ANY_COLUMN = "UPDATE versions SET seq = NULL, branch = NULL, prev = NULL, "
            + "merged_from = NULL, history_chain = NULL, has_snapshot = NULL, state_digest = NULL";

    @Test
    void theDigestAskedOnceIsReadFromTheColumnWithTheBlobGone() throws SQLException {
        DataSource ds = freshDatabase();
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, "p");
        execute(ds, "UPDATE versions SET state_digest = NULL"); // a row from between V11 and V16

        for (Version version : all.values()) {
            assertEquals(version.stateDigest(), provider.stateDigestOf("p", version.id()), "first ask");
        }
        destroyEveryBlob(ds, provider, all);

        for (Version version : all.values()) {
            assertEquals(version.stateDigest(), provider.stateDigestOf("p", version.id()),
                    "the digest of " + version.id() + " from the column the first question filled");
        }
    }

    @Test
    void anyOneQuestionFillsEveryColumnSoTheOthersReadNoBlobEither() throws SQLException {
        DataSource ds = freshDatabase();
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, "p");
        execute(ds, BEFORE_ANY_COLUMN);

        for (Version version : all.values()) {
            provider.headerOf("p", version.id()); // only the header is asked
        }
        destroyEveryBlob(ds, provider, all);

        for (Version version : all.values()) {
            assertEquals(VersionHeader.of(version), provider.headerOf("p", version.id()), "header of " + version.id());
            assertEquals(version.hasSnapshot(), provider.carriesSnapshot("p", version.id()),
                    "has_snapshot of " + version.id());
            assertEquals(version.stateDigest(), provider.stateDigestOf("p", version.id()),
                    "digest of " + version.id());
            assertEquals(version.branch(), provider.branchOf("p", version.id()), "branch of " + version.id());
        }
    }

    @Test
    void aFilledRowIsTheRowThisBuildWouldHaveWritten() throws SQLException {
        DataSource ds = freshDatabase();
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, "p");
        List<List<Object>> asInserted = columns(ds);
        execute(ds, BEFORE_ANY_COLUMN);

        for (Version version : all.values()) {
            provider.carriesSnapshot("p", version.id());
        }

        assertEquals(asInserted, columns(ds), "every column as the INSERT wrote it, nulls included");
    }

    @Test
    void eachOldRowCountsOneFallbackAndNoMore() throws SQLException {
        DataSource ds = freshDatabase();
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, "p");
        assertEquals(Map.of("branch", 0L, "has-snapshot", 0L, "header", 0L, "state-digest", 0L),
                provider.blobFallbacks());
        execute(ds, BEFORE_ANY_COLUMN);

        for (int round = 0; round < 3; round++) {
            for (Version version : all.values()) {
                provider.stateDigestOf("p", version.id());
                provider.headerOf("p", version.id());
            }
        }

        assertEquals(Map.of("branch", 0L, "has-snapshot", 0L, "header", 0L, "state-digest", (long) all.size()),
                provider.blobFallbacks(),
                "the digest question reached every row first and filled it, so nothing after it fell back");
    }

    @Test
    void aRowThatAnswersFromItsColumnsIsNotTouched() throws SQLException {
        DataSource ds = freshDatabase();
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, "p");
        // A column that lies, so a write would show: a row this build wrote never falls back to be corrected.
        VersionId root = all.keySet().iterator().next();
        execute(ds, "UPDATE versions SET history_chain = 'not-the-chain' WHERE id = '" + root.value() + "'");

        provider.stateDigestOf("p", root);
        provider.headerOf("p", root);

        assertEquals("not-the-chain", provider.headerOf("p", root).historyChain());
        assertEquals(0L, provider.blobFallbacks().values().stream().mapToLong(Long::longValue).sum());
    }

    @Test
    void aVersionWithoutASnapshotKeepsItsNullDigest() throws SQLException {
        DataSource ds = freshDatabase();
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        Map<VersionId, Version> all = aHistoryWithSnapshotsEveryOtherVersion(provider, "p");
        execute(ds, BEFORE_ANY_COLUMN);
        for (Version version : all.values()) {
            provider.stateDigestOf("p", version.id());
        }
        destroyEveryBlob(ds, provider, all);

        int without = 0;
        for (Version version : all.values()) {
            if (!version.hasSnapshot()) {
                without++;
                assertTrue(!provider.carriesSnapshot("p", version.id()), "filled as no snapshot: " + version.id());
                assertNull(provider.stateDigestOf("p", version.id()), "and so no digest: " + version.id());
            }
        }
        assertTrue(without >= 2, "the premise: some versions carry no snapshot");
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

    /** Every blob unreadable, and the premise checked: a question that reaches a blob now throws. */
    private static void destroyEveryBlob(DataSource ds, JdbcPersistenceProvider provider,
                                         Map<VersionId, Version> all) throws SQLException {
        execute(ds, "UPDATE versions SET data = X'00'");
        assertThrows(RuntimeException.class, () -> provider.version("p", all.keySet().iterator().next()),
                "the premise: no blob can be read");
    }

    private static List<List<Object>> columns(DataSource ds) throws SQLException {
        List<List<Object>> rows = new ArrayList<>();
        try (Connection c = ds.getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT id, seq, branch, prev, merged_from, history_chain, has_snapshot, "
                     + "state_digest FROM versions ORDER BY id")) {
            while (rs.next()) {
                List<Object> row = new ArrayList<>();
                for (int i = 1; i <= 8; i++) {
                    row.add(rs.getObject(i));
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private static void execute(DataSource ds, String sql) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate(sql);
        }
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:old-rows-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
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
