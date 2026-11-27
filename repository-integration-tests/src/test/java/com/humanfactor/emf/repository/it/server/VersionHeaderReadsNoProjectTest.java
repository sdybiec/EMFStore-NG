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
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionHeader;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import java.lang.reflect.InvocationTargetException;
import java.time.Instant;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The commit path reads a version's header and not the project it carries (D-207).
 *
 * <p>Sonoteca's first import of a 44,400-file library exhausted a 2.5 GB heap for the second time, and the
 * biggest object in the dump was a local in {@code RepositoryService.lambda$commit$0}: one
 * {@code InMemoryProject} retaining <b>651,952,384 bytes</b>. It came from
 * {@code VersioningEngine.commit}'s {@code provider.version(projectId, branch.head())}, and {@code append} —
 * the only thing that received it — read its branch, its id and its history chain. The project was decoded on
 * every commit, grew with the library, and was never looked at.
 *
 * <p>D-230 is the same defect found once before, at {@code prepareSnapshot}, and the narrower fix it produced
 * is {@code PersistenceProvider.branchOf}. This generalises that to the commit path, which needs three fields
 * rather than one.
 *
 * <h2>What each test here is for</h2>
 *
 * <ul>
 *   <li><b>The copy has to agree with the blob.</b> The header is denormalised into columns while {@code data}
 *       stays authoritative, which is two places holding the same six fields. A test is the only thing that
 *       keeps them the same.
 *   <li><b>A row written before the columns existed must still read right.</b> There is no backfill; a null
 *       {@code branch} means "ask the blob". If that fallback were wrong, every database upgraded by this
 *       build would answer wrong for its existing history and no other test would notice.
 *   <li><b>And the commit path must not decode.</b> The first two could both pass while {@code commit} went on
 *       calling {@code version()} — which is exactly the state this project was in between D-230 and now, with
 *       a cheap accessor available and the expensive one still being called.
 * </ul>
 */
class VersionHeaderReadsNoProjectTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "test");
    private static int dbSeq;

    @Nested
    class The_header_in_the_columns {

        @Test
        void agrees_with_the_one_in_the_blob_for_every_version() {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            RepositoryService service = new RepositoryService(provider);
            String project = "headers";

            service.share(project, bookProject(), LOG);
            // RETRY-POLICY: not a retry loop. One thread, one service, five sequential commits, each reading
            // the head it is about to append to — nothing contends, so nothing is re-attempted and a refusal
            // here would be a failure rather than something to race again.
            for (int i = 0; i < 5; i++) {
                service.commit(project, Branch.DEFAULT, service.headOf(project, Branch.DEFAULT),
                        setTitle("t" + i), LOG, "author");
            }

            List<Version> all = provider.versions(project);
            assertEquals(6, all.size(), "the root plus five commits");
            for (Version version : all) {
                // The whole point of the change, asserted the only way that cannot drift: against the blob
                // itself. Field by field rather than by equals(), so a failure names which one disagreed.
                VersionHeader fromColumns = provider.headerOf(project, version.id());
                VersionHeader fromBlob = VersionHeader.of(version);
                assertEquals(fromBlob.id(), fromColumns.id(), "id of " + version.id());
                assertEquals(fromBlob.branch(), fromColumns.branch(), "branch of " + version.id());
                assertEquals(fromBlob.sequence(), fromColumns.sequence(), "sequence of " + version.id());
                assertEquals(fromBlob.previous(), fromColumns.previous(), "previous of " + version.id());
                assertEquals(fromBlob.mergedFrom(), fromColumns.mergedFrom(), "mergedFrom of " + version.id());
                assertEquals(fromBlob.historyChain(), fromColumns.historyChain(),
                        "historyChain of " + version.id());
                assertEquals(fromBlob.branch(), provider.branchOf(project, version.id()),
                        "and branchOf agrees too, which reads one column rather than six");
            }
        }

        /**
         * And the nullable fields are really null rather than empty strings.
         *
         * <p>{@code previous} is null for the root and {@code mergedFrom} for everything that is not a merge.
         * A JDBC round trip is where that distinction gets quietly turned into {@code ""}, and a {@code null}
         * {@code previous} is how {@code assertContiguous} and the history walk recognise the root.
         */
        @Test
        void keeps_null_null_for_the_root_and_for_anything_unmerged() {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            RepositoryService service = new RepositoryService(provider);
            String project = "nulls";

            VersionId root = service.share(project, bookProject(), LOG).id();
            VersionId second = service.commit(project, Branch.DEFAULT, root, setTitle("t"), LOG, "a").id();

            assertNull(provider.headerOf(project, root).previous(), "the root version has no parent");
            assertNull(provider.headerOf(project, root).mergedFrom(), "and is not a merge");
            assertEquals(root, provider.headerOf(project, second).previous(), "the second links to the root");
            assertNull(provider.headerOf(project, second).mergedFrom(), "and is not a merge either");
        }

        /**
         * And answers with every blob destroyed, which is what reading no blob means (Sonoteca D-1028).
         *
         * <p>The counting provider below sees calls made on the provider, and a provider falling back to its blob
         * calls its own {@code version()}, which no proxy sees. A header that fell back on every row would pass
         * the commit-path test; it cannot pass this one.
         */
        @Test
        void answers_with_every_blob_unreadable() throws SQLException {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            RepositoryService service = new RepositoryService(provider);
            String project = "unreadable";
            service.share(project, bookProject(), LOG);
            // RETRY-POLICY: not a retry loop. One thread, one service, three sequential commits onto the head
            // each has just read, so nothing contends and a refusal would be a failure, not a race to retry.
            for (int i = 0; i < 3; i++) {
                service.commit(project, Branch.DEFAULT, service.headOf(project, Branch.DEFAULT),
                        setTitle("t" + i), LOG, "author");
            }
            List<Version> all = provider.versions(project);
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE versions SET data = X'00'");
            }
            for (Version version : all) {
                assertEquals(VersionHeader.of(version), provider.headerOf(project, version.id()),
                        "the header of " + version.id() + " from the columns alone");
                assertEquals(version.branch(), provider.branchOf(project, version.id()), "and its branch");
            }
        }

        /** An absent version is an absent version either way, which is what the merge path's check relies on. */
        @Test
        void and_an_absent_version_is_refused_rather_than_invented() {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            new RepositoryService(provider).share("absent", bookProject(), LOG);

            assertThrows(IllegalArgumentException.class,
                    () -> provider.headerOf("absent", VersionId.of("v99")));
        }
    }

    @Nested
    class A_row_written_before_the_columns_existed {

        /**
         * Reads out of the blob, because that is what a null {@code branch} means.
         *
         * <p>Simulated by nulling the columns on rows this build wrote, which is exactly the state an upgraded
         * database is in: the DDL adds the columns, nothing backfills them, and every existing row has them
         * null. If this did not work, the first commit after an upgrade would be onto a base whose branch read
         * as null.
         */
        @Test
        void still_reads_the_right_header() throws SQLException {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            RepositoryService service = new RepositoryService(provider);
            String project = "upgraded";

            service.share(project, bookProject(), LOG);
            service.commit(project, Branch.DEFAULT, service.headOf(project, Branch.DEFAULT),
                    setTitle("t"), LOG, "a");
            List<VersionHeader> before = new ArrayList<>();
            for (Version version : provider.versions(project)) {
                before.add(provider.headerOf(project, version.id()));
            }

            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE versions SET branch = NULL, seq = NULL, prev = NULL, "
                        + "merged_from = NULL, history_chain = NULL");
            }

            for (VersionHeader was : before) {
                VersionHeader now = provider.headerOf(project, was.id());
                assertEquals(was, now, "the header of " + was.id() + " out of the blob");
                assertEquals(was.branch(), provider.branchOf(project, was.id()),
                        "and branchOf falls back to the codec's header sniff");
            }
        }

        /** And committing onto such a base works, which is the thing a user upgrading would actually do. */
        @Test
        void and_a_commit_onto_it_succeeds() throws SQLException {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
            RepositoryService service = new RepositoryService(provider);
            String project = "upgraded-commit";

            service.share(project, bookProject(), LOG);
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE versions SET branch = NULL, seq = NULL, history_chain = NULL");
            }

            Version appended = service.commit(project, Branch.DEFAULT,
                    service.headOf(project, Branch.DEFAULT), setTitle("after an upgrade"), LOG, "a");

            assertEquals(Branch.DEFAULT, appended.branch());
            assertNotNull(appended.historyChain(), "and the new version has a chain folded onto the old one");
            // The new row has its columns, so the fallback is paid once per old row and never again.
            assertEquals(Branch.DEFAULT, provider.headerOf(project, appended.id()).branch());
        }
    }

    @Nested
    class The_commit_path {

        /**
         * Appends without decoding a project, when the commit stores no snapshot.
         *
         * <p><b>The first version of this test asserted the wrong number and the test caught it.</b> It drove
         * {@code RepositoryService.commit} and expected zero {@code version()} reads; it saw six across three
         * commits, and the two per commit were not this defect. {@code RepositoryService} resolves the base
         * unconditionally — {@code engine.resolve(projectId, expectedBase)} — because {@code validator.validate}
         * is §14.1's structural trust boundary and validating a change package against a state needs the state.
         * That materialisation is acknowledged in the code at that line and is a different cost from this one:
         * it was the 652 MB local the heap dump named, and this change removes the <em>second</em> whole project
         * the same commit was holding.
         *
         * <p>So the claim is tested where the claim is: on {@code VersioningEngine}, which is what changed.
         * {@code commit} resolves the head's branch through {@code branchOf} (D-230), decides whether a snapshot
         * is due, and only then needs state. On a commit that stores no snapshot — four in five at the default
         * interval — nothing on this path needs a project at all, and before this change it decoded one anyway.
         *
         * <p>The snapshot condition is read off the appended version rather than computed from the interval, so
         * the test cannot be fooled by a configuration it did not set: where a snapshot did land, a resolve was
         * legitimate and the assertion is skipped, and the counter is checked over the commits where it was not.
         */
        @Test
        void never_decodes_a_whole_project_for_a_commit_that_stores_no_snapshot() {
            DataSource ds = freshDatabase();
            AtomicInteger versionReads = new AtomicInteger();
            AtomicInteger headerReads = new AtomicInteger();
            PersistenceProvider provider =
                    counting(new JdbcPersistenceProvider(ds), versionReads, headerReads);
            VersioningEngine engine = new VersioningEngine(provider);
            String project = "engine-counted";

            engine.share(project, bookProject(), LOG);

            int checked = 0;
            for (int i = 0; i < 6; i++) {
                versionReads.set(0);
                headerReads.set(0);
                Version appended = engine.commit(project, Branch.DEFAULT, setTitle("t" + i), LOG);
                if (appended.snapshot() != null) {
                    continue; // a snapshot landed here, so resolving the base was the point
                }
                checked++;
                assertEquals(0, versionReads.get(),
                        "commit " + appended.id() + " stores no snapshot and still decoded a project (D-207)");
                assertTrue(headerReads.get() >= 1,
                        "and it asked for the base's header instead");
            }
            assertTrue(checked > 0, "no commit stored a snapshot-free version, so nothing was asserted");
        }
    }

    /**
     * The real provider, wrapped so that two of its reads are counted and every other call passes through.
     *
     * <p>A proxy rather than a hand-written decorator, and rather than a subclass — {@code
     * JdbcPersistenceProvider} is final, which is right, and un-finalising production code to let a test
     * observe it would be the test changing the thing it is measuring. Written out by hand this would be
     * twenty-odd delegating methods that say nothing, and the next method added to the interface would break
     * this file rather than the thing it tests.
     *
     * <p>The counted calls still reach the real provider, so the commit under test is a real commit against
     * real H2 and not a fake that could agree with a wrong expectation.
     */
    private static PersistenceProvider counting(
            PersistenceProvider real, AtomicInteger versionReads, AtomicInteger headerReads) {
        return (PersistenceProvider) Proxy.newProxyInstance(
                PersistenceProvider.class.getClassLoader(),
                new Class<?>[] {PersistenceProvider.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("version") && args != null && args.length == 2) {
                        versionReads.incrementAndGet();
                    } else if (method.getName().equals("headerOf")) {
                        headerReads.incrementAndGet();
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException thrownByTheProvider) {
                        // Unwrapped, or every expectation about what the provider refuses becomes an
                        // assertion about reflection instead.
                        throw thrownByTheProvider.getCause();
                    }
                });
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:hdr-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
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
