package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.integrity.KeyedUniquenessConstraint;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.partition.ContainmentFragmentingStrategy;
import com.humanfactor.emf.repository.partition.Partition;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Which readers leave a lazily-resolved project lazy, and which materialise it</b> — the convention ADR 0017
 * phase 6 depends on, made checkable.
 *
 * <h2>The hazard</h2>
 *
 * <p>A {@link BlobBackedProject} reads elements out of its blob on demand, and {@code Project} offers two
 * accessors for that:
 *
 * <ul>
 *   <li>{@code element(id)} <b>promotes</b> — it decodes and then keeps the result in the overlay, because "a
 *       handed-out element must be the one that is kept": a caller that mutates what it was given must be
 *       mutating the project;</li>
 *   <li>{@code elementForReading(id)} does not, and its contract says the caller must not retain or mutate what
 *       it is handed.</li>
 * </ul>
 *
 * <p>So <b>a loop over {@code elementIds()} calling {@code element(id)} materialises the whole project</b>, and
 * leaves it holding its blob <em>and</em> a full overlay — strictly worse than the {@code InMemoryProject} the
 * lazy path exists to avoid. Nothing enforces the choice: it is two method names and a javadoc sentence, and 29
 * production callers use the promoting one correctly because they touch a handful of elements each.
 *
 * <p><b>This matters more than it looks, because the feature's whole value is downstream of it.</b> A resolve's
 * cost is not what the resolve allocates; it is what the resolve allocates plus whatever the next method does to
 * the result. {@code WhatAResolveCostsByProviderTest} measures the first half. This pins the second.
 *
 * <h2>Why it can be a behavioural test rather than a review rule</h2>
 *
 * <p>{@link BlobBackedProject#residentElements()} returns the overlay size, so "did this reader materialise the
 * project?" is a number before and after rather than a judgement about code. That is the only reason this exists
 * as a test: a source-level rule about which accessor to call would be a lint, and a lint cannot tell a loop over
 * every id from a lookup of one.
 *
 * <h2>What it pins, including the answers that read as defects</h2>
 *
 * <p>Every reader below is recorded with the answer it gives <em>today</em>, the two walkers included. A test
 * asserting only that the digest path is lazy would be silent about the ones that are not, which is how the
 * situation it describes came about. When a walker is changed to read without promoting, this arrives as an edit
 * to an assertion that stated the old answer out loud.
 */
class WhoLeavesALazyProjectLazyTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId CH1 = ModelElementId.fromString("ch1");
    private static final ModelElementId CH2 = ModelElementId.fromString("ch2");
    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "laziness");
    private static int dbSeq;

    @Nested
    class A_whole_project_reader_that_only_reads {

        @Test
        void a_digest_leaves_it_lazy() {
            BlobBackedProject lazy = lazyHead();
            int before = lazy.residentElements();

            String digest = ProjectDigest.of(lazy);

            assertTrue(digest.startsWith(ProjectDigest.PREFIX), "the digest did no work: " + digest);
            assertEquals(before, lazy.residentElements(),
                    "ProjectDigest promoted elements into the overlay, so a digest over a lazily-resolved "
                            + "project now materialises it — which is the cost phase 6 removed");
        }

        @Test
        void a_canonical_form_leaves_it_lazy() {
            BlobBackedProject lazy = lazyHead();
            int before = lazy.residentElements();

            String canonical = ProjectDigest.canonicalForm(lazy);

            assertTrue(!canonical.isEmpty(), "the canonical form was empty, so this measured nothing");
            assertEquals(before, lazy.residentElements(),
                    "ProjectDigest.canonicalForm promoted elements into the overlay");
        }

        @Test
        void a_wire_encode_leaves_it_lazy() {
            BlobBackedProject lazy = lazyHead();
            int before = lazy.residentElements();

            Object encoded = WireCodec.encodeProject(lazy);

            assertTrue(encoded != null, "the wire encode returned nothing, so this measured nothing");
            assertEquals(before, lazy.residentElements(),
                    "WireCodec.encodeProject promoted elements into the overlay. It reads through "
                            + "elementForReading precisely so it does not — see its comment at the loop");
        }

        @Test
        void the_containment_fragmenting_strategy_partitions_without_materialising() {
            // It was in the group below, pinned as a walker that promotes, with the instruction to
            // move the case here rather than delete it so the change is visible. This is that move.
            // It matters more than the other one: partition-scoped reading is the feature the
            // strategy exists for, and computing partitions by materialising the project costs
            // exactly what asking for one partition was meant to save.
            BlobBackedProject lazy = lazyHead();
            int before = lazy.residentElements();

            List<Partition> partitions = new ContainmentFragmentingStrategy(
                    ContainmentPolicy.of(Set.of("chapters")), Set.of()).partition(lazy);

            assertTrue(!partitions.isEmpty(), "the fixture should partition into something");
            assertEquals(before, lazy.residentElements(),
                    "partitioning promoted elements into the overlay — it reads through "
                            + "elementForReading precisely so it does not");
        }

        @Test
        void and_still_says_the_same_thing_about_the_shape_it_found() {
            // The other half of the move: a reader that stops promoting is only an improvement if
            // it still answers what it used to. Asserted against the eager project, which is the
            // one whose partitioning was never in doubt, and compared with the lazy answer.
            BlobBackedProject lazy = lazyHead();
            ContainmentFragmentingStrategy strategy =
                    new ContainmentFragmentingStrategy(ContainmentPolicy.of(Set.of("chapters")), Set.of());

            List<Partition> fromLazy = strategy.partition(lazy);
            // libraryProject() is what lazyHead() shared, before the three title commits -- and a
            // title is an attribute, so the containment the partitioner reads is the same model.
            List<Partition> fromEager = strategy.partition(libraryProject());

            assertEquals(fromEager.size(), fromLazy.size(),
                    "the same project read two ways has to partition the same way");
            for (int each = 0; each < fromEager.size(); each++) {
                assertEquals(fromEager.get(each).root(), fromLazy.get(each).root(),
                        "partition " + each + " has a different root");
                assertEquals(fromEager.get(each).members(), fromLazy.get(each).members(),
                        "partition " + each + " holds different members");
            }
        }

        @Test
        void walking_the_ids_alone_leaves_it_lazy() {
            BlobBackedProject lazy = lazyHead();
            int before = lazy.residentElements();

            int seen = 0;
            for (ModelElementId id : lazy.elementIds()) {
                assertTrue(id != null);
                seen++;
            }

            assertTrue(seen >= 3, "the fixture should carry at least the three elements, saw " + seen);
            assertEquals(before, lazy.residentElements(),
                    "iterating ids promoted elements — the id walk reads the index and must touch no bodies");
        }
    }

    /**
     * <b>The one that still materialises it, pinned as it is.</b>
     *
     * <p>It iterates every id and calls the promoting accessor, so against a lazily-resolved project it leaves
     * the project holding its blob and a full overlay. Recorded rather than fixed here for two reasons: the fix
     * is its own to make (it would need {@code elementForReading}, and for that the contract — do not retain, do
     * not mutate — has to actually hold of what it does with the element), and <b>it is not established that a
     * lazy project reaches it in production</b>. Searching its callers found constructions and javadoc mentions,
     * not a call site taking a resolve's result.
     *
     * <p>So this is a loaded gun with no proven caller, which is a different thing from a live defect and worth
     * recording as the former. What it is <em>not</em> is hypothetical: the class of mistake is one method name,
     * and it has been made twice in this tree.
     *
     * <p><b>There were two.</b> {@code ContainmentFragmentingStrategy} was the other, and it moved to the group
     * above when partition-scoped reading gave it the production caller this comment says it lacked — which is
     * the difference between the two cases rather than a change of heart: a constraint check that materialises
     * is a cost, and a partitioner that materialises defeats the feature it exists for.
     */
    @Nested
    class A_walker_that_promotes {

        @Test
        void the_keyed_uniqueness_constraint_materialises_what_it_walks() {
            BlobBackedProject lazy = lazyHead();
            int before = lazy.residentElements();

            new KeyedUniquenessConstraint(FeatureConflictPolicy.defaults()).check(lazy);

            assertTrue(lazy.residentElements() > before,
                    "the constraint no longer promotes, which is an improvement — move this case to the group "
                            + "above rather than deleting it, so the change is visible");
        }
    }

    private static int countIds(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    /**
     * A project resolved through its stored bytes, with a replay in front of it.
     *
     * <p>The head is deliberately not the snapshot: a resolve that lands on one replays nothing, and the
     * replay is what makes {@code residentElements()} non-zero to begin with — {@code apply} promotes the
     * elements its operations touch, correctly, which is exactly the small-overlay state these readers are
     * supposed to leave alone.
     */
    private static BlobBackedProject lazyHead() {
        JdbcPersistenceProvider jdbc = new JdbcPersistenceProvider(freshDatabase());
        VersioningEngine engine = new VersioningEngine(jdbc, 25);
        RepositoryService service = new RepositoryService(engine);
        String project = "laziness-" + (++dbSeq);

        VersionId head = engine.share(project, libraryProject(), LOG).id();
        for (int i = 0; i < 3; i++) {
            head = service.commit(project, Branch.DEFAULT, head, setTitle("t" + i), LOG, null, null).id();
        }
        Project resolved = engine.resolve(project, head);
        return assertInstanceOf(BlobBackedProject.class, resolved,
                "this store should serve the lazy read; see WhichPathAResolveTakesTest for which do");
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:laziness-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    /** Three elements with a reference between them, so a walker has something to walk. */
    private static InMemoryProject libraryProject() {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.references("chapters").addAll(List.of(CH1, CH2)); // the list is mutable and write-through
        p.addElement(book);
        p.addElement(ModelElement.create(CH1, "Chapter"));
        p.addElement(ModelElement.create(CH2, "Chapter"));
        return p;
    }

    private static ChangePackage setTitle(String value) {
        List<AbstractOperation> ops = List.of(new AttributeOperation(BOOK, "title", null, value));
        return new ChangePackage(ops, LOG);
    }
}
