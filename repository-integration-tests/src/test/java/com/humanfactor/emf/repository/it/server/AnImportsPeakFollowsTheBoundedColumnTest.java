package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.snapshot.SnapshotPolicy;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR 0017 phase 7's end-to-end verification, in the form this repository can actually close.
 *
 * <h2>What was owed, and what this is</h2>
 * Phase 7's "done when" (§8, row 7) reads: <i>"the embedder's import, re-run end to end, holds a peak the
 * steady-state column of §6 predicts rather than the right-hand one — which is the only way to tell phase 7
 * from a comment saying it should help."</i> The ADR then says that is <b>not closeable here</b>, because it
 * names the embedder's own 44,400-file library on the embedder's own machine.
 *
 * <p><b>That remains true and this test does not claim otherwise.</b> What was separable, and had not been
 * separated, is the <em>mechanism</em> the done-when is about. §6's two columns differ in exactly one
 * measurable: the overlay — the elements a replay promotes — is <b>0.84% of the project</b> in the steady-state
 * column and <b>100% of it</b> in the right-hand one, because "a snapshot whose replay window contains a bulk
 * import holds every element that import created, so the overlay <i>is</i> the project". §5.4's bound exists to
 * move an import from the second column to the first. Whether it does is a question about overlay size, and
 * {@code BlobBackedProject.residentElements()} answers it exactly, with no heap measurement and no GC noise.
 *
 * <p>So what is closed here is: <b>an import run end to end through the real commit path, on both arms, lands
 * in the column §6 predicts.</b> What is still owed is the embedder's figure at the embedder's scale, and §8's
 * row is left saying so.
 *
 * <h2>Why two scales rather than one ratio</h2>
 * A single overlay percentage would be a fact about the sizes this test happens to pick. The property §6's
 * columns actually assert is an <em>asymptote</em>: the unbounded overlay grows with the import and the bounded
 * one does not. So the import runs at two scales in the same JVM and the four numbers are compared against each
 * other — which is also the only form {@code CLAUDE.md} permits, since it forbids comparing absolutes across
 * runs and asks for ratios inside one.
 *
 * <h2>The counter-arm is the measurement, not a control</h2>
 * {@code SnapshotPolicy.fixed} with an interval the import never reaches is the pre-phase-7 behaviour: no
 * snapshot is taken during the import, so the head resolves against a base that predates it. Without that arm
 * the bounded numbers would be unfalsifiable — any overlay could be called small. With it, the two columns are
 * told apart by measurement rather than by the ADR saying they differ, which is what row 7 asks for.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AnImportsPeakFollowsTheBoundedColumnTest {

    private static final LogMessage LOG = new LogMessage("scott", Instant.ofEpochSecond(1), "an import");

    /** The operation bound §5.4 adds. Crossed repeatedly by the import below, which is the point. */
    private static final int BOUND = 500;

    /** Versions between snapshots. High enough that the interval never fires during an import. */
    private static final int INTERVAL = 10_000;

    /** Elements per commit of the import. */
    private static final int PER_COMMIT = 100;

    private static int dbSeq;

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:phase7peak" + dbSeq++ + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    /** One arm's result: what the head resolved to, and how much of it the resolve is holding. */
    private record Arm(int elements, int overlay, long digest) {

        /** The overlay as a percentage of the project — §6's columns, in the unit §6 states them in. */
        double overlayPercent() {
            return 100.0 * overlay / elements;
        }
    }

    /**
     * A bulk import, end to end: a small project, then {@code commits} commits each creating {@code PER_COMMIT}
     * new elements, then a resolve of the head.
     *
     * <p>Deliberately the real path — {@code RepositoryService.share}, {@code commit}, {@code resolve} over a
     * real H2 store — because row 7 asks for an import "re-run end to end" and an in-memory provider with a
     * hand-built history would be a different claim.
     */
    private static Arm importOf(SnapshotPolicy policy, int commits) {
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(freshDatabase());
        VersioningEngine engine = new VersioningEngine(provider, policy);
        RepositoryService service = new RepositoryService(engine);

        InMemoryProject seed = new InMemoryProject();
        for (int i = 0; i < 10; i++) {
            ModelElement e = ModelElement.create(id("seed-" + i), "Track");
            e.setAttribute("title", "Seeded track " + i);
            seed.addElement(e);
        }
        VersionId head = service.share("p", seed, LOG).id();

        for (int c = 0; c < commits; c++) {
            List<AbstractOperation> ops = new ArrayList<>();
            for (int i = 0; i < PER_COMMIT; i++) {
                // A create is the import's unit of work. An AttributeOperation on an unknown id was the first
                // attempt and creates nothing -- the project stayed at its ten seeds and every overlay read 0,
                // which is the shape of a measurement with no subject rather than a finding.
                ModelElement created = ModelElement.create(id("import-" + c + "-" + i), "Track");
                created.setAttribute("title", "Imported track " + c + "/" + i);
                ops.add(new CreateDeleteOperation(created, false));
            }
            head = service.commit("p", Branch.DEFAULT, new ChangePackage(ops, LOG), LOG).id();
        }

        Project resolved = engine.resolve("p", head);
        BlobBackedProject lazy = assertInstanceOf(BlobBackedProject.class, resolved,
                "phase 6 made resolve hand back a blob-backed project; without that there is no overlay to measure");

        int elements = 0;
        for (ModelElementId ignored : resolved.elementIds()) {
            elements++;
        }
        return new Arm(elements, lazy.residentElements(), ProjectDigest.of(resolved).hashCode());
    }

    /**
     * The verification: the bounded arm's overlay is flat in the size of the import, the unbounded arm's is the
     * import.
     *
     * <p>Four measurements, one JVM. The two arms must agree about the model at each scale — otherwise the
     * comparison is between two different projects — and disagree about the overlay in the direction §6 predicts.
     */
    @Test
    void a_bounded_import_lands_in_the_steady_state_column_and_an_unbounded_one_in_the_right_hand_column() {
        int small = 10;
        int large = 20;

        Arm boundedSmall = importOf(SnapshotPolicy.bounded(INTERVAL, BOUND), small);
        Arm boundedLarge = importOf(SnapshotPolicy.bounded(INTERVAL, BOUND), large);
        Arm unboundedSmall = importOf(SnapshotPolicy.fixed(INTERVAL), small);
        Arm unboundedLarge = importOf(SnapshotPolicy.fixed(INTERVAL), large);

        String measured = String.format(
                "%n  bounded   %d commits: overlay %d of %d (%.1f%%)%n"
                        + "  bounded   %d commits: overlay %d of %d (%.1f%%)%n"
                        + "  unbounded %d commits: overlay %d of %d (%.1f%%)%n"
                        + "  unbounded %d commits: overlay %d of %d (%.1f%%)",
                small, boundedSmall.overlay(), boundedSmall.elements(), boundedSmall.overlayPercent(),
                large, boundedLarge.overlay(), boundedLarge.elements(), boundedLarge.overlayPercent(),
                small, unboundedSmall.overlay(), unboundedSmall.elements(), unboundedSmall.overlayPercent(),
                large, unboundedLarge.overlay(), unboundedLarge.elements(), unboundedLarge.overlayPercent());

        // The arms describe the same model at each scale, or nothing below is a comparison.
        assertEquals(unboundedSmall.elements(), boundedSmall.elements(), "same import, same project" + measured);
        assertEquals(unboundedLarge.elements(), boundedLarge.elements(), "same import, same project" + measured);
        assertEquals(unboundedSmall.digest(), boundedSmall.digest(),
                "the cadence is not a correctness property, so the states must be equal" + measured);
        assertEquals(unboundedLarge.digest(), boundedLarge.digest(), "likewise at the larger scale" + measured);

        // The import really did double, or "flat in the size of the import" is a statement about nothing.
        assertEquals(10 + small * PER_COMMIT, boundedSmall.elements(), "the small import's size" + measured);
        assertEquals(10 + large * PER_COMMIT, boundedLarge.elements(), "the large import's size" + measured);

        // §6's right-hand column: the overlay is the whole import. NOT the whole project -- the seeds are in
        // the base snapshot and so are not promoted, which is why this is `small * PER_COMMIT` and not
        // `elements()`. The first version of this test asserted the latter and was wrong by exactly the ten
        // seeds; the correction is the measurement being more specific than the ADR's prose, not less.
        assertEquals(small * PER_COMMIT, unboundedSmall.overlay(),
                "unbounded, the base predates the import so the replay promotes every element it created"
                        + measured);
        assertEquals(large * PER_COMMIT, unboundedLarge.overlay(), "and likewise at the larger scale" + measured);
        assertEquals(unboundedLarge.overlay() - unboundedSmall.overlay(), (large - small) * PER_COMMIT,
                "so the overlay grows by exactly what is added to the import: §6's right-hand column, where "
                        + "the overlay IS the import and the bound buys nothing" + measured);

        // §6's steady-state column: the overlay is the replay window, so it does not grow with the import.
        assertTrue(boundedLarge.overlay() <= BOUND + PER_COMMIT,
                "bounded, the overlay stays inside the window TheOperationBoundTest pins -- the bound plus one "
                        + "commit -- however long the import runs" + measured);
        assertTrue(boundedSmall.overlay() <= BOUND + PER_COMMIT, "at both scales" + measured);
        assertTrue(boundedLarge.overlay() <= boundedSmall.overlay() + PER_COMMIT,
                "and doubling the import does not grow it. Not asserted as equality: where the import ends "
                        + "relative to the last snapshot decides the remainder, so the measured figures oscillate "
                        + "inside the window (400 at ten commits, 200 at twenty) rather than holding one value"
                        + measured);
        assertTrue(boundedLarge.overlay() * 4 < unboundedLarge.overlay(),
                "and the two columns are told apart by measurement rather than by the ADR saying they differ"
                        + measured);
    }

    /**
     * What this does not close, asserted so the limit cannot be mistaken for an oversight.
     *
     * <p>The overlay is a <b>count of elements</b>, not the megabytes §6 tabulates. Converting one to the other
     * needs the 1,476 bytes-per-element figure from the embedder's heap dump, which is a property of that
     * model on that machine — so this test can say which column an import lands in, and cannot say what the
     * peak was in bytes. Phase 7's row stays open for that reason, and this test is cited beside it rather
     * than in place of it.
     *
     * <p>Stated as an executable assertion rather than prose because a limitation in a comment is one a later
     * reader may not reach: the overlay is small but <em>not zero</em>, and anyone tempted to read this class
     * as "the bound removes the peak" is contradicted here.
     */
    @Test
    void and_the_overlay_is_a_count_of_elements_rather_than_a_figure_in_bytes() {
        Arm bounded = importOf(SnapshotPolicy.bounded(INTERVAL, BOUND), 10);

        assertTrue(bounded.overlay() > 0,
                "the bound shrinks the overlay to the replay window; it does not remove it, and §6's "
                        + "steady-state column is ~0.84% rather than 0%");
        assertTrue(bounded.overlay() < bounded.elements(),
                "but it is no longer the whole project, which is the difference between the two columns");
    }
}
