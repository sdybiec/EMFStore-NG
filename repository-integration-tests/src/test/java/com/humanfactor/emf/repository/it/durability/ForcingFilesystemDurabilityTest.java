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
 * Can a <b>forcing filesystem</b> give H2 the power-loss durability it does not have on its own?
 *
 * <h2>Where this comes from</h2>
 * {@link H2PowerLossDurabilityTest} measured that H2 issues no {@code fsync} while committing at any
 * {@code WRITE_DELAY}, so a power cut loses every acknowledged commit. {@code adding-a-backend-database.md} §6
 * then names a fourth option that the measurement put on the table: rather than change engine, keep H2 and bind
 * a filesystem that forces underneath it — H2 exposes its store through the same {@code FilePath} SPI this
 * harness is built on, so it is a smaller change than a new engine. It was listed as unmeasured in both cost
 * and sufficiency. This measures both.
 *
 * <h2>What a forcing filesystem can and cannot be</h2>
 * A {@code FilePath} layer sees bytes, not transactions. So the only thing it can do is fsync after
 * <em>every</em> write — the strongest durability a filesystem can impose on a database that is not asking for
 * it. The question is whether strongest is <b>sufficient</b>:
 *
 * <blockquote>Durable bytes are not a recoverable database. A cut can still land with a chunk half-appended or
 * a header not yet pointing at it, and forcing every write makes that partial state <em>durable</em> rather
 * than absent.</blockquote>
 *
 * <p>So the cut here is armed to fire <b>inside a write sequence</b>, not between operations. A cut taken while
 * the store is at rest is the easy case; a database is most likely to survive exactly the states it was
 * deliberately left in.
 *
 * <h2>What is asserted</h2>
 * The invariant is the one an acknowledgement means, and no more: <b>a commit the server returned from is
 * present after the cut.</b> Work still in flight is legitimately lost — that is what a power cut is. Whether
 * the database reopens at all is the weaker precondition, and it is asserted separately so a failure says which
 * of the two broke.
 */
class ForcingFilesystemDurabilityTest {

    private static final String PROJECT = "durability";
    private static final int COMMITS = 20;

    /**
     * Writes to allow before the armed cut fires.
     *
     * <p>Measured, not guessed: the whole workload is 68 writes, so the first attempt at 120 never fired and
     * the anti-vacuity guard said so. 40 lands the cut inside the run with real commits behind it and real
     * commits still to come, which is the only position that tests anything.
     */
    private static final int WRITES_BEFORE_CUT = 40;
    private static final AtomicInteger DB = new AtomicInteger();

    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("durability", Instant.ofEpochSecond(1_700), "commit");

    @TempDir
    Path dir;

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

    private String url(String dbName) {
        return "jdbc:h2:file:" + PowerCutFileSystem.SCHEME + ":" + dir.resolve(dbName).toAbsolutePath()
                + ";DB_CLOSE_ON_EXIT=FALSE;DB_CLOSE_DELAY=-1;WRITE_DELAY=0;TRACE_LEVEL_FILE=0";
    }

    private static JdbcDataSource dataSourceFor(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    /**
     * Commits until the armed cut fires, and returns how many commits the server acknowledged before it did.
     *
     * <p>The cut arrives as an {@code IOException} out of the middle of whatever H2 was doing, so the count is
     * taken from completed {@code commit} calls only — a commit that threw is not acknowledged and is not owed
     * to anybody.
     */
    private int commitUntilTheCutFires(String url) {
        // A cut armed early enough lands while H2 is still creating the store, before anything is acknowledged.
        // That is a real power cut and not a harness failure — it simply carries no durability claim, since
        // nothing was promised to anybody yet.
        VersioningEngine engine;
        try {
            keepAlive = dataSourceFor(url).getConnection();
            engine = new VersioningEngine(new JdbcPersistenceProvider(dataSourceFor(url)));

            InMemoryProject initial = new InMemoryProject();
            initial.addElement(ModelElement.create(book, "Book"));
            engine.share(PROJECT, initial, log);
        } catch (SQLException | RuntimeException stoppedBeforeAnyPromise) {
            keepAlive = null;
            return 0;
        }
        int acknowledged = 1; // the share is v0, and it returned

        for (int i = 0; i < COMMITS; i++) {
            try {
                engine.commit(PROJECT, new ChangePackage(
                        List.of(new AttributeOperation(book, "title", null, "title-" + i)), log), log);
                acknowledged++;
            } catch (RuntimeException stopped) {
                break; // the machine stopped mid-commit; this one was never acknowledged
            }
        }
        forgetTheDatabase();
        return acknowledged;
    }

    /**
     * Evicts H2's cached store, so a reopen reads the stable image rather than live memory.
     *
     * <p>{@code DB_CLOSE_DELAY=-1} keeps the database object alive in H2's engine after the cut. Without this
     * every case here would "survive" perfectly by reading the in-memory state the cut was supposed to destroy
     * — a false pass that looks exactly like a real one.
     */
    private void forgetTheDatabase() {
        if (keepAlive == null) {
            return;
        }
        try (Statement st = keepAlive.createStatement()) {
            st.execute("SHUTDOWN IMMEDIATELY");
        } catch (Exception expected) {
            // The channels are already dead; failing on the way down is the point.
        }
        keepAlive = null;
    }

    /** Versions readable after reopening — {@code 0} when the project or its branch did not survive at all. */
    private int survivingVersions(String url) {
        try {
            VersioningEngine engine = new VersioningEngine(new JdbcPersistenceProvider(dataSourceFor(url)));
            return engine.history(PROJECT, Branch.DEFAULT).size();
        } catch (RuntimeException gone) {
            return 0;
        }
    }

    /**
     * <b>The measurement.</b> Both arms, at every position the cut can land.
     *
     * <p>A cut armed at one write index is a sample of one, and a sample of one satisfies every hypothesis
     * about many: it says the store survived <em>that</em> moment, which is the claim least worth making about
     * a durability mechanism. So the position is swept across the whole workload at single-write resolution —
     * mid-chunk, between chunk and header, during a shrink — and each position is a fresh database.
     *
     * <p>Both arms run at each position, because the forced result only means something against the unforced
     * one. If the unforced arm survived equally well the cut would not be discriminating and the sweep would be
     * measuring nothing; if it lost everywhere, the forcing is carrying the whole difference.
     */
    @Test
    void everyAcknowledgedCommitSurvivesACutAtEveryPosition() {
        int positions = 0;
        int positionsThatCut = 0;
        int positionsWithACommitToLose = 0;
        int unforcedLosses = 0;
        StringBuilder forcedLosses = new StringBuilder();

        // 160 and not 64, and the reason is a measurement rather than a preference (D-210). The window is
        // a count of *writes*, and what the floor below needs is a count of *commits* inside it: making
        // `versions.data` a LOB raised the writes per commit — 4.7 fsyncs per commit as the cost arm of this
        // same class reports — so the old window reached 5 positions with a commit at stake against a floor of
        // 10, while losing nothing. The instrument was right and the calibration was stale, which is the same
        // call D-207 made about ProductionForcingFilesystemTest's window for the same kind of reason. The
        // floor is deliberately left alone: it is what says the sweep is discriminating, and moving it to fit
        // an observation is how an adequacy guard stops being one.
        for (int cutAfter = 4; cutAfter <= 160; cutAfter++) {
            PowerCutFileSystem.reset();
            PowerCutFileSystem.forceEveryWrite();
            PowerCutFileSystem.armCutAfterWrites(cutAfter);
            String forcedUrl = url("sweep-f-" + DB.incrementAndGet());
            int forcedAcked = commitUntilTheCutFires(forcedUrl);
            boolean fired = PowerCutFileSystem.armedCutFired();
            int forcedSurvived = survivingVersions(forcedUrl);
            keepAlive = null;

            PowerCutFileSystem.reset();
            PowerCutFileSystem.armCutAfterWrites(cutAfter);
            String plainUrl = url("sweep-p-" + DB.incrementAndGet());
            int plainAcked = commitUntilTheCutFires(plainUrl);
            int plainSurvived = survivingVersions(plainUrl);
            keepAlive = null;

            positions++;
            if (fired) {
                positionsThatCut++;
            }
            if (forcedAcked > 1) {
                positionsWithACommitToLose++;
            }
            if (plainSurvived < plainAcked) {
                unforcedLosses++;
            }
            if (forcedSurvived != forcedAcked) {
                forcedLosses.append(String.format("%n  cut@%-3d acknowledged=%-3d survived=%-3d",
                        cutAfter, forcedAcked, forcedSurvived));
            }
        }

        System.out.printf("%n==== forcing filesystem, cut swept over every write position ====%n"
                        + "  positions swept                  %d%n"
                        + "  positions where the cut fired    %d%n"
                        + "  positions with a commit at stake %d%n"
                        + "  FORCED   positions losing data   %d%n"
                        + "  UNFORCED positions losing data   %d%n"
                        // H2 has threads of its own and a cut can land mid-task, killing one. The harness
                        // absorbs those (PowerCutFileSystem.absorbOrDelegate) instead of letting the JVM print
                        // a hundred frames into a passing test's log -- but absorbed is not the same as
                        // unobserved, so the count is reported here rather than hidden. It is racy by nature:
                        // zero is an ordinary reading and says the cleanup never happened to be in flight.
                        + "  background deaths absorbed       %d%n",
                positions, positionsThatCut, positionsWithACommitToLose,
                forcedLosses.length() == 0 ? 0 : forcedLosses.toString().split("cut@").length - 1,
                unforcedLosses, PowerCutFileSystem.absorbedBackgroundFailures());

        assertTrue(positionsThatCut >= positions / 2,
                "only " + positionsThatCut + " of " + positions + " positions fired a cut, so most of this "
                        + "sweep ran to completion and tested nothing");
        assertTrue(positionsWithACommitToLose >= 10,
                "only " + positionsWithACommitToLose + " positions had an acknowledged commit behind them, so "
                        + "the sweep is mostly cutting before anything was promised");
        assertTrue(unforcedLosses > 0,
                "the unforced arm lost nothing at any of " + positions + " cut positions, so the cut is not "
                        + "discriminating between forcing and not forcing and the forced result below is not "
                        + "evidence of anything");
        assertEquals("", forcedLosses.toString(),
                "a forcing filesystem lost acknowledged commits at some cut positions, so forcing every write "
                        + "is not sufficient on its own: durable bytes left H2 in a state it could not recover "
                        + "to the acknowledged point." + forcedLosses);
    }

    /**
     * <b>The cost.</b> How many fsyncs a forcing filesystem would charge per acknowledged commit.
     *
     * <p>This model promotes bytes with an array copy rather than a real {@code fsync}, so it can count the
     * syncs an operator would pay for and cannot time them. The count is the portable half of the answer: a
     * real fsync is somewhere between tens of microseconds and several milliseconds depending on the device, so
     * syncs-per-commit is what turns into a number on a given disk.
     */
    @Test
    void theCostIsCountedInFsyncsPerCommit() {
        String url = url("cost-" + DB.incrementAndGet());
        PowerCutFileSystem.forceEveryWrite();

        int acknowledged = commitUntilTheCutFires(url);
        long syncs = PowerCutFileSystem.autoForceCount();
        long bytes = PowerCutFileSystem.bytesWritten();
        keepAlive = null;

        assertTrue(syncs > 0, "the forcing filesystem forced nothing, so it is not in effect");
        System.out.printf("%n==== cost of forcing every write ====%n"
                        + "  acknowledged commits %d%n  fsyncs               %d%n"
                        + "  fsyncs per commit    %.1f%n  bytes written        %d%n",
                acknowledged, syncs, syncs / (double) acknowledged, bytes);

        assertTrue(syncs >= acknowledged,
                "fewer syncs (" + syncs + ") than acknowledged commits (" + acknowledged + "), which would mean "
                        + "writes are not one-to-one with forces and this is not measuring what it claims");
    }
}
