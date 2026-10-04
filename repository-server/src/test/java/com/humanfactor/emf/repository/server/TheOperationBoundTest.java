package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.snapshot.SnapshotPolicy;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Phase 7 of ADR 0017: a snapshot interval counts commits, and what a snapshot costs is the work between them.
 *
 * <p>D-220 measured that raising the interval from 5 to 100 changed how <em>often</em> a ~250 MB snapshot
 * happened and not what it cost, and D-222 measured why: a snapshot's cost is its replay window's touched set, and
 * a window containing a bulk import holds every element that import created — 23,615 of 23,614 — where a window of
 * ordinary editing holds 0.84%. An interval cannot tell those apart, because an import commit and an edit commit
 * both count as one.
 *
 * <p>So the policy gains a second lever: <b>operations since the last snapshot</b>. Operations are an upper bound
 * on the elements a window can touch — 0.559 per operation measured on an import, 1.000 on a bulk edit, never
 * above one — so bounding them bounds what a lazy project has to hold.
 *
 * <h2>What these tests are careful about</h2>
 *
 * <p>The bound <b>arms the next commit</b> rather than the crossing one, because the counter changes inside the
 * write lock after the decision is taken — which is what lets the unlocked {@code prepareSnapshot} and the locked
 * {@code append} reach the same answer without threading the pending package through every overload. A reader
 * would reasonably expect self-triggering, so it is asserted rather than described: the commit that crosses the
 * bound carries no snapshot and the one after it does.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TheOperationBoundTest {

    private static final LogMessage LOG = new LogMessage("scott", Instant.ofEpochSecond(1), "a commit");

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    /** A project of {@code n} elements. */
    private static InMemoryProject project(int n) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < n; i++) {
            project.addElement(ModelElement.create(id("element-" + i), "Track"));
        }
        return project;
    }

    /** One composite carrying {@code operations} attribute edits — {@code operations + 1} counting the composite. */
    private static ChangePackage packageOf(int operations, String marker) {
        List<AbstractOperation> inner = new ArrayList<>();
        for (int i = 0; i < operations; i++) {
            inner.add(new AttributeOperation(id("element-" + i), "title", null, marker + "-" + i));
        }
        return new ChangePackage(List.of(new CompositeOperation(inner)), LOG);
    }

    /** Which sequence numbers carried a snapshot. */
    private static List<Integer> snapshotsIn(RepositoryService service, String projectId) {
        List<Integer> at = new ArrayList<>();
        for (Version version : service.getHistory(projectId, Branch.DEFAULT)) {
            if (version.snapshot() != null) {
                at.add(version.sequence());
            }
        }
        return at;
    }

    @Nested
    class The_bound_itself {

        @Test
        void a_window_that_crosses_the_bound_snapshots_the_commit_after_it() {
            // Interval 1000 so it never fires; the bound is the only thing that can.
            RepositoryService service =
                    new RepositoryService(new VersioningEngine(new InMemoryPersistenceProvider(),
                            SnapshotPolicy.bounded(1_000, 50)));
            service.share("p", project(20), LOG);
            VersionId head = service.getHistory("p", Branch.DEFAULT).get(0).id();

            // 60 operations in one commit: over the bound of 50, but the counter was 0 when this was decided.
            head = service.commit("p", Branch.DEFAULT, packageOf(60, "first"), LOG).id();
            assertEquals(List.of(0), snapshotsIn(service, "p"),
                    "only the share snapshots; the crossing commit arms the next one rather than itself");

            service.commit("p", Branch.DEFAULT, packageOf(1, "second"), LOG);
            assertEquals(List.of(0, 2), snapshotsIn(service, "p"),
                    "the commit after the crossing one takes the snapshot");
        }

        @Test
        void a_snapshot_resets_the_window() {
            VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(),
                    SnapshotPolicy.bounded(1_000, 50));
            RepositoryService service = new RepositoryService(engine);
            service.share("p", project(20), LOG);
            assertEquals(0, engine.operationsSinceSnapshot("p"), "the share stored a snapshot");

            service.commit("p", Branch.DEFAULT, packageOf(60, "first"), LOG);
            assertEquals(61, engine.operationsSinceSnapshot("p"),
                    "sixty edits and the composite that carries them");

            service.commit("p", Branch.DEFAULT, packageOf(1, "second"), LOG);
            assertEquals(0, engine.operationsSinceSnapshot("p"),
                    "that commit snapshotted, so the window starts again");
        }

        @Test
        void many_small_commits_accumulate_until_they_cross_it() {
            RepositoryService service =
                    new RepositoryService(new VersioningEngine(new InMemoryPersistenceProvider(),
                            SnapshotPolicy.bounded(1_000, 20)));
            service.share("p", project(20), LOG);
            for (int i = 0; i < 12; i++) {
                service.commit("p", Branch.DEFAULT, packageOf(2, "edit" + i), LOG); // 3 operations each
            }
            // 3 operations a commit, bound 20: the seventh commit's window is 21, so the eighth snapshots.
            assertEquals(List.of(0, 8), snapshotsIn(service, "p"),
                    "an edit-shaped workload reaches the bound slowly, which is the point of a bound on work");
        }

        @Test
        void no_bound_is_the_default_and_behaves_as_it_always_did() {
            RepositoryService service =
                    new RepositoryService(new VersioningEngine(new InMemoryPersistenceProvider(),
                            SnapshotPolicy.fixed(1_000)));
            service.share("p", project(20), LOG);
            for (int i = 0; i < 5; i++) {
                service.commit("p", Branch.DEFAULT, packageOf(10_000, "huge" + i), LOG);
            }
            assertEquals(List.of(0), snapshotsIn(service, "p"),
                    "fifty thousand operations and no snapshot: what an interval alone does");
        }

        @Test
        void the_interval_still_fires_on_its_own() {
            RepositoryService service =
                    new RepositoryService(new VersioningEngine(new InMemoryPersistenceProvider(),
                            SnapshotPolicy.bounded(3, Integer.MAX_VALUE)));
            service.share("p", project(5), LOG);
            for (int i = 0; i < 7; i++) {
                service.commit("p", Branch.DEFAULT, packageOf(1, "edit" + i), LOG);
            }
            assertEquals(List.of(0, 3, 6), snapshotsIn(service, "p"),
                    "the bound is an additional reason to snapshot, never a reason not to");
        }
    }

    @Nested
    class What_the_bound_is_for {

        /**
         * The whole point, stated as a measurement rather than as an interval: with a bound, the window a snapshot
         * has to hold stays near the bound however large the commits are. Without one it is the whole history.
         */
        @Test
        void the_window_a_snapshot_must_hold_stays_bounded_however_big_the_commits_are() {
            VersioningEngine bounded = new VersioningEngine(new InMemoryPersistenceProvider(),
                    SnapshotPolicy.bounded(1_000, 500));
            RepositoryService withBound = new RepositoryService(bounded);
            withBound.share("p", project(100), LOG);

            VersioningEngine unbounded = new VersioningEngine(new InMemoryPersistenceProvider(),
                    SnapshotPolicy.fixed(1_000));
            RepositoryService withoutBound = new RepositoryService(unbounded);
            withoutBound.share("p", project(100), LOG);

            long worstBounded = 0;
            long worstUnbounded = 0;
            for (int i = 0; i < 10; i++) {
                withBound.commit("p", Branch.DEFAULT, packageOf(400, "import" + i), LOG);
                withoutBound.commit("p", Branch.DEFAULT, packageOf(400, "import" + i), LOG);
                worstBounded = Math.max(worstBounded, bounded.operationsSinceSnapshot("p"));
                worstUnbounded = Math.max(worstUnbounded, unbounded.operationsSinceSnapshot("p"));
            }

            assertTrue(worstBounded <= 500 + 401,
                    "the worst window with a bound of 500 was " + worstBounded
                            + "; the bound plus one commit is what it is allowed to be");
            assertEquals(4_010, worstUnbounded,
                    "and without one it is every operation ever committed");
            assertTrue(snapshotsIn(withBound, "p").size() > 3,
                    "snapshots: " + snapshotsIn(withBound, "p"));
            assertEquals(List.of(0), snapshotsIn(withoutBound, "p"),
                    "the counter-arm took exactly one, at the share");
        }
    }
}
