package com.humanfactor.emf.repository.it.durability;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Does H2 at {@code WRITE_DELAY=0} survive a <b>power cut</b>, or only a process crash? <b>Only a process
 * crash.</b>
 *
 * <h2>The gap this closes</h2>
 * {@code deployment-sizing-and-tuning.md} §3 makes {@code WRITE_DELAY=0} mandatory on every file-backed H2 URL
 * and calls it <em>correctness rather than tuning</em>, on the strength of a {@code SIGKILL} probe: at the
 * default it lost tens of thousands of acknowledged commits, and at {@code WRITE_DELAY=0} it lost none. §4 then
 * records what that probe could not say and leaves it open — that H2 was verified only against process crash
 * while PostgreSQL's {@code synchronous_commit} fsyncs WAL, so "some of PostgreSQL's cost may be a guarantee
 * rather than overhead".
 *
 * <p>Killing a process leaves the kernel running and its page cache intact, so a {@code SIGKILL} test cannot
 * tell a database that <b>wrote</b> from one that also <b>forced</b>. Power loss is the failure that separates
 * them. {@link PowerCutFileSystem} models the page cache so the question can be asked without a machine to
 * unplug.
 *
 * <h2>What was measured</h2>
 * With the store held open — which is how a server runs — <b>H2 issues no {@code fsync} at all while
 * committing</b>, at any {@code WRITE_DELAY}. The setting changes how many bytes reach the operating system, not
 * whether they reach the disk:
 *
 * <pre>
 *   WRITE_DELAY=0                      21 commits, 0 forces
 *   (H2 default)                       21 commits, 0 forces
 *   WRITE_DELAY=1                      21 commits, 0 forces
 *   WRITE_DELAY=0, RETENTION_TIME=0    21 commits, 4 forces  (chunk recycling, not per commit)
 * </pre>
 *
 * <p>So {@code WRITE_DELAY=0} buys exactly what the {@code SIGKILL} probe measured and no more: the bytes are in
 * the page cache, so a dying <em>process</em> loses nothing and a dying <em>machine</em> loses everything back
 * to whenever H2 last flushed for its own reasons. §3's rule is right; its stated reason was too strong.
 *
 * <p><b>This does not show that H2 cannot be made power-loss durable</b> — only that no setting tried here
 * produced a per-commit fsync. It also does not model a disk whose own write cache lies about a completed
 * flush, or a torn page; see {@link PowerCutFileSystem} for what the model leaves out.
 */
class H2PowerLossDurabilityTest {

    private static final String PROJECT = "durability";
    private static final int COMMITS = 20;
    private static final AtomicInteger DB = new AtomicInteger();

    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("durability", Instant.ofEpochSecond(1_700), "commit");

    @TempDir
    Path dir;

    /**
     * Held open for the life of a case, so H2 keeps the store open rather than closing and reopening it between
     * the provider's per-operation connections.
     *
     * <p>It is not a convenience. Measured on plain H2, 26 open/close cycles cost ~5.8 s of store churn — the
     * same with {@code WRITE_DELAY=0} and without — and, far more importantly, <b>the close path is where H2's
     * flushes happen</b>. A harness that reopened the database between commits would have been measuring
     * close-time durability and reporting it as commit-time durability, which is the exact confusion this file
     * exists to resolve. The first version of it did.
     */
    private Connection keepAlive;

    @BeforeEach
    void installTheFilesystem() {
        PowerCutFileSystem.install();
    }

    @AfterEach
    void removeTheFilesystem() {
        keepAlive = null;
        PowerCutFileSystem.uninstall();
    }

    private String url(String dbName, String settings) {
        return "jdbc:h2:file:" + PowerCutFileSystem.SCHEME + ":" + dir.resolve(dbName).toAbsolutePath()
                + ";DB_CLOSE_ON_EXIT=FALSE;DB_CLOSE_DELAY=-1;TRACE_LEVEL_FILE=0" + settings;
    }

    private static JdbcDataSource dataSourceFor(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    /**
     * Cuts power, and makes H2 forget the database it is holding open.
     *
     * <p>{@code DB_CLOSE_DELAY=-1} keeps the store cached in H2's engine, so dropping the page cache alone would
     * not be a cut — the next open would reuse live in-memory state and every case here would pass.
     * {@code SHUTDOWN IMMEDIATELY} evicts it without the flush-and-compact a normal close performs, and it is
     * issued <em>after</em> the channels are dead so anything it tries to write fails the way a stopped machine
     * would.
     */
    private void cutPower() {
        PowerCutFileSystem.cutPower();
        try (Statement st = keepAlive.createStatement()) {
            st.execute("SHUTDOWN IMMEDIATELY");
        } catch (Exception expected) {
            // The machine stopped; a write failing on the way down is the point.
        }
        keepAlive = null;
    }

    /** Shares a project and commits {@code COMMITS} versions through the production write path. */
    private int commitThrough(String url) {
        try {
            keepAlive = dataSourceFor(url).getConnection();
        } catch (SQLException e) {
            throw new IllegalStateException("could not open " + url, e);
        }
        VersioningEngine engine = new VersioningEngine(new JdbcPersistenceProvider(dataSourceFor(url)));

        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        engine.share(PROJECT, initial, log);

        int acknowledged = 1; // the share is v0, and it returned
        for (int i = 0; i < COMMITS; i++) {
            engine.commit(PROJECT, new ChangePackage(
                    List.of(new AttributeOperation(book, "title", null, "title-" + i)), log), log);
            acknowledged++;
        }
        return acknowledged;
    }

    /**
     * Versions readable after reopening — {@code 0} when the project or its branch did not survive at all.
     *
     * <p>Returning a number rather than letting the exception escape keeps every assertion below a plain
     * comparison, so a case cannot pass by catching something it did not expect.
     */
    private int survivingVersions(String url) {
        try {
            VersioningEngine engine = new VersioningEngine(new JdbcPersistenceProvider(dataSourceFor(url)));
            return engine.history(PROJECT, Branch.DEFAULT).size();
        } catch (RuntimeException gone) {
            return 0;
        }
    }

    /**
     * <b>The measurement.</b> At {@code WRITE_DELAY=0}, a power cut loses acknowledged commits.
     *
     * <p>This answers the question §4 left open, and its result is the opposite of what the sizing guidance
     * implies. Every one of these commits returned to its caller before the cut.
     */
    @Test
    void atWriteDelayZeroAPowerCutLosesAcknowledgedCommits() {
        String url = url("wd0-" + DB.incrementAndGet(), ";WRITE_DELAY=0");

        int acknowledged = commitThrough(url);
        long forcesWhileCommitting = PowerCutFileSystem.forceCount();
        cutPower();

        int survived = survivingVersions(url);
        assertTrue(survived < acknowledged,
                "H2 at WRITE_DELAY=0 kept all " + acknowledged + " acknowledged versions across a power cut, "
                        + "having called force() " + forcesWhileCommitting + " times while committing. If that "
                        + "is genuine then this file's conclusion is wrong and the sizing guide is right — but "
                        + "check first that the cut is real, because a harness that cannot lose anything "
                        + "reports every configuration durable.");
    }

    /**
     * <b>The mechanism.</b> No {@code WRITE_DELAY} produces a per-commit fsync when the store is held open.
     *
     * <p>The loss above could in principle be a cut landing at an unlucky moment. This says why it is not: the
     * bytes were never offered to the disk in the first place. {@code WRITE_DELAY} moves how much is
     * <em>written</em> — 12 KB deferred at the default against 397 KB written through at zero — and leaves the
     * number of forces at zero either way.
     */
    @Test
    void noWriteDelaySettingFsyncsPerCommit() {
        for (String settings : List.of(";WRITE_DELAY=0", "", ";WRITE_DELAY=1")) {
            PowerCutFileSystem.reset();
            String label = settings.isEmpty() ? "(defaults)" : settings;

            commitThrough(url("probe-" + DB.incrementAndGet(), settings));

            assertEquals(0, PowerCutFileSystem.forceCount(),
                    "H2 with '" + label + "' called force() while committing. That is the opposite of what was "
                            + "measured and would mean this file's conclusion no longer holds — recheck the "
                            + "finding before changing the assertion.");
            assertTrue(PowerCutFileSystem.bytesWritten() > 0,
                    "nothing was written at all with '" + label + "', so nothing here is being measured");
            keepAlive = null;
        }
    }

    /**
     * The one setting that provokes any flush at all still does not flush per commit.
     *
     * <p>{@code RETENTION_TIME=0} makes H2 recycle chunks eagerly, and that path does sync — four times across
     * twenty-one commits here. It is included because the first probe of this, driving plain inserts rather
     * than the Vellum write path, saw <b>zero</b> for this setting too: the workload decides whether the chunk
     * recycler runs, so a synthetic probe understated it. Four is still not twenty-one, so an acknowledgement
     * is not backed by a flush; but "no setting ever forces" would have been wrong, and it is the sort of wrong
     * that a tidier claim hides.
     */
    @Test
    void evenEagerChunkRecyclingDoesNotFlushPerCommit() {
        PowerCutFileSystem.reset();
        int acknowledged = commitThrough(url("retention-" + DB.incrementAndGet(), ";WRITE_DELAY=0;RETENTION_TIME=0"));
        long forces = PowerCutFileSystem.forceCount();

        assertTrue(forces > 0,
                "RETENTION_TIME=0 forced nothing, so the workload is not reaching the chunk recycler and this "
                        + "case is measuring the same thing as the one above rather than the exception to it");
        assertTrue(forces < acknowledged,
                "RETENTION_TIME=0 forced " + forces + " times across " + acknowledged + " acknowledged "
                        + "versions, which is per-commit flushing. If that holds, this configuration is "
                        + "power-loss durable and the recommendation in the sizing guide should change.");
        keepAlive = null;
    }

    /**
     * <b>Anti-vacuity.</b> The harness can see a force when one actually happens.
     *
     * <p>Every assertion above is that a counter stayed at zero, and a counter that is never incremented reads
     * identically to one that is never reached. So this drives H2 down a path where it <em>does</em> flush — a
     * clean close — and requires the count to move. Until this passes, "zero forces while committing" is not a
     * measurement, it is a broken instrument.
     */
    @Test
    void theHarnessSeesAForceWhenH2ActuallyFlushes() {
        String url = url("flush-" + DB.incrementAndGet(), ";WRITE_DELAY=0");
        commitThrough(url);
        assertEquals(0, PowerCutFileSystem.forceCount(), "precondition: no force while committing");

        cleanShutdown();

        assertTrue(PowerCutFileSystem.forceCount() > 0,
                "H2 did not force even on a clean shutdown, so this harness cannot observe a force at all and "
                        + "every zero above is meaningless");
        assertTrue(PowerCutFileSystem.bytesForced() > 0,
                "force() was called but promoted no bytes, so the model counts flushes it does not perform");
    }

    /**
     * <b>The contrast, and what H2 does guarantee.</b> A clean shutdown is durable across the cut.
     *
     * <p>This bounds the finding: the data is not being lost by the harness, nor by a defect in the write path.
     * It reaches the disk when H2 decides to flush. What it does not do is reach the disk when a <em>commit
     * returns</em>, which is where an acknowledgement's meaning lives.
     */
    @Test
    void aCleanShutdownIsDurableAcrossThePowerCut() {
        String url = url("clean-" + DB.incrementAndGet(), ";WRITE_DELAY=0");
        int acknowledged = commitThrough(url);

        cleanShutdown();
        PowerCutFileSystem.cutPowerKeepingChannels();

        assertEquals(acknowledged, survivingVersions(url),
                "a cleanly shut-down H2 lost data across a power cut, which would mean the harness discards "
                        + "forced bytes rather than unforced ones");
    }

    private void cleanShutdown() {
        try (Connection c = keepAlive; Statement st = c.createStatement()) {
            st.execute("SHUTDOWN");
        } catch (SQLException e) {
            throw new IllegalStateException("clean shutdown failed", e);
        }
        keepAlive = null;
    }
}
