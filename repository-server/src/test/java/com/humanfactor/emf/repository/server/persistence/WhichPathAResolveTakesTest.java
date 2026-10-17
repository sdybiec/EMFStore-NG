package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Which of the two base-state paths a {@code resolve} actually takes</b> — the fact ADR 0017 phase 6 is about,
 * and the one thing nothing asserted.
 *
 * <h2>Why this test exists</h2>
 *
 * <p>{@code VersioningEngine.baseStateOf} chooses between two ways to obtain the state a resolve replays onto:
 *
 * <ul>
 *   <li>the <b>lazy</b> path, when the provider implements {@link LazySnapshotReads} — the snapshot reads through
 *       the stored bytes and no project is materialised, which is the whole of ADR 0017;</li>
 *   <li>the <b>eager</b> path otherwise — {@code provider.version(id).snapshot().state()}, a full decode and a
 *       deep copy of the entire project.</li>
 * </ul>
 *
 * <p>The choice is an {@code instanceof} against the <b>outermost</b> provider, so <b>a decorator that does not
 * implement the interface removes the capability for everything underneath it</b>. One production decorator
 * still does not: the chaos provider, so a fault-injection run resolves differently from production.
 *
 * <h2>What this class was written for, and what has since changed</h2>
 *
 * <p>It was written when {@link CachingPersistenceProvider} did not implement the capability either — and that
 * decorator is on by default ({@code vellum.cache.enabled=true}), so <b>the documented default configuration
 * took the eager path on every resolve</b>, the opposite of what phase 6 was built for. The mechanism was
 * deliberate and the consequence was written down nowhere: {@code JdbcPersistenceProvider.lazySnapshotAt} said
 * the lazy read was "deliberately not cached" because it is a fresh {@code SELECT data}, and routing it through
 * the cache would have traded a memory hit for a blob fetch per resolve.
 *
 * <p>Measuring that trade settled it against forwarding — 2 to 18 times the time, with H2 in process and the
 * I/O therefore free ({@code WhatAResolveCostsByProviderTest}) — and the cache now <em>caches the blob</em>
 * instead, so a resolve pays neither the fetch nor the materialisation. The assertions below moved with it, and
 * are left phrased so that the move is visible rather than invisible.
 *
 * <h2>There was already a guard for this, and it cannot express this</h2>
 *
 * <p>{@code CachingProviderDelegationTest.theCachingDecoratorDelegatesEveryInterfaceMethod} exists precisely to
 * stop the decorator forgetting to forward something: it enumerates
 * {@code PersistenceProvider.class.getMethods()} and requires each to be declared on
 * {@link CachingPersistenceProvider}. It passes, and it is right to pass. <b>It is structurally unable to see
 * this gap</b>, because the gap is not a method left undelegated — it is a <em>second interface the decorator does not
 * implement at all</em>, so there are no methods for that guard to find missing.
 *
 * <p>That is the transferable part. A delegation check scoped to one interface says nothing about the others a
 * delegate might satisfy, and the pattern gives no hint that there are others: a capability probed by
 * {@code instanceof} is invisible to every reflective check over the declared type.
 *
 * <h2>Why it asserts an implementation class, which is normally the wrong thing to assert</h2>
 *
 * <p>The two paths differ in no result anyone can observe: both answer the same elements with the same values.
 * They differ in <em>what they allocated to be able to</em>, and the only cheap, deterministic witness of that is
 * which {@code Project} implementation comes back — {@link BlobBackedProject} for the lazy path, an in-memory
 * graph for the eager one. An allocation assertion would be the honest alternative and is machine-specific; this
 * is the shape, and it is exact. So the coupling is deliberate: <b>the implementation class is the fact under
 * test</b>, not an incidental detail of it.
 *
 * <h2>What this pins, and what it does not</h2>
 *
 * <p>It pins <em>today's</em> answer for all four providers, including the two that read as defects. A test that
 * only asserted the lazy path works would have passed throughout the period in which the default configuration
 * did not use it. When either shape under consideration lands — the decorator delegating, or the cache holding
 * blobs so the lazy read is served from memory — it arrives as an edit to an assertion that states the old
 * answer out loud, which is the point.
 *
 * <p>It does not assert that the eager path is wrong. That is a measurement nobody has taken yet: the lazy read
 * is a database round trip and the eager one is heap, and which is preferable depends on the store.
 */
class WhichPathAResolveTakesTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "which path");
    private static int dbSeq;

    @Nested
    class A_resolve {

        @Test
        void reads_through_the_blob_when_the_store_is_a_bare_jdbc_provider() {
            JdbcPersistenceProvider jdbc = new JdbcPersistenceProvider(freshDatabase());
            assertTrue(jdbc.readsSnapshotsLazily(),
                    "the lazy read is on by default; withEagerSnapshotReads() is the opt-out");

            assertInstanceOf(BlobBackedProject.class, resolveHeadOf(jdbc),
                    "ADR 0017 phase 6: the snapshot reads from the stored bytes, so nothing is materialised");
        }

        @Test
        void reads_through_the_blob_with_the_snapshot_cache_in_front_of_it_too() {
            JdbcPersistenceProvider jdbc = new JdbcPersistenceProvider(freshDatabase());
            CachingPersistenceProvider cached =
                    new CachingPersistenceProvider(jdbc, new BoundedSnapshotCache(64L * 1024 * 1024));

            assertTrue(LazySnapshotReads.class.isAssignableFrom(CachingPersistenceProvider.class),
                    "the decorator forwards the capability, so the engine's probe finds it");
            assertTrue(jdbc.readsSnapshotsLazily(),
                    "and the store underneath is the one that actually serves it");

            assertInstanceOf(BlobBackedProject.class, resolveHeadOf(cached),
                    "so the default deployment no longer materialises the project on every resolve. This "
                            + "assertion said InMemoryProject until the cache learned to hold the blob -- the "
                            + "edit is the record of the change, which is why the old answer was asserted");
        }

        @Test
        void materialises_when_the_store_has_been_asked_to_read_eagerly() {
            JdbcPersistenceProvider eager = new JdbcPersistenceProvider(freshDatabase()).withEagerSnapshotReads();

            assertFalse(eager.readsSnapshotsLazily());
            assertTrue(LazySnapshotReads.class.isAssignableFrom(JdbcPersistenceProvider.class),
                    "the type still carries the capability; the instance declines to serve it");
            assertInstanceOf(InMemoryProject.class, resolveHeadOf(eager),
                    "the opt-out exists so the pre-phase-6 behaviour can be measured against the new one");
        }

        @Test
        void materialises_against_an_in_memory_store_because_there_are_no_bytes_to_be_lazy_about() {
            assertInstanceOf(InMemoryProject.class, resolveHeadOf(new InMemoryPersistenceProvider()),
                    "this one is correct rather than a gap: the provider holds decoded graphs, so there is "
                            + "no blob an index could be built over");
        }
    }

    /**
     * <b>Every provider in the tree has decided, out loud, whether it serves the lazy read.</b>
     *
     * <p>The tests above pin the four providers that exist. This one is about the fifth: a decorator added later
     * silently removes the capability from everything it wraps, and the only symptom is a latency and a heap
     * profile. That is the same shape as the one being recorded here, so it is worth a guard rather than a
     * second discovery.
     *
     * <p>A new provider fails this until it is listed with the answer its author intended — which is the whole
     * mechanism: the list is a decision record that the build keeps honest, not an inventory.
     */
    @Nested
    class Every_provider_in_the_tree {

        /** Each provider in {@code repository-server/src/main}, and whether it serves {@link LazySnapshotReads}. */
        private final Map<String, Boolean> declared = Map.of(
                // Serves it: the one store with bytes to read through.
                "JdbcPersistenceProvider", true,
                // Correctly does not: holds decoded graphs, so there is no blob to index.
                "InMemoryPersistenceProvider", false,
                // Serves it, since it learned to cache the blob and build the lazy snapshot over the cached
                // bytes. It answered `false` here until then, which is what made the default deployment resolve
                // eagerly — the subject this class was written for.
                "CachingPersistenceProvider", true,
                // Does not: the chaos decorator, so fault-injection runs exercise the eager path and not the one
                // production takes. Worth knowing when reading a chaos result about resolve cost.
                "FaultInjectingPersistenceProvider", false);

        @Test
        void has_decided_whether_it_serves_the_lazy_snapshot_read() throws Exception {
            Map<String, Boolean> actual = new TreeMap<>();
            for (Path source : providerSources()) {
                String type = source.getFileName().toString().replace(".java", "");
                Class<?> clazz = Class.forName(fullyQualified(source));
                actual.put(type, LazySnapshotReads.class.isAssignableFrom(clazz));
            }

            assertEquals(new TreeSet<>(declared.keySet()), actual.keySet(),
                    "a provider this list does not name is one whose lazy-read behaviour nobody chose. Add "
                            + "it with the answer you intend and a comment saying why — see this class's javadoc "
                            + "for what the answer costs either way");

            assertEquals(new TreeMap<>(declared), actual,
                    "a provider's capability no longer matches what this list says it decided");
        }

        private List<Path> providerSources() throws IOException {
            Path main = Path.of("src", "main", "java").toAbsolutePath().normalize();
            try (Stream<Path> tree = Files.walk(main)) {
                List<Path> found = new ArrayList<>();
                for (Path p : tree.filter(p -> p.toString().endsWith(".java")).toList()) {
                    if (Files.readString(p).contains("implements PersistenceProvider")) {
                        found.add(p);
                    }
                }
                assertNotNull(found);
                assertTrue(!found.isEmpty(),
                        "no provider sources found under " + main + " — re-point this scan before trusting it");
                return found;
            }
        }

        /**
         * The binary name of a source file, built from the path's <b>segments</b> rather than its spelling.
         *
         * <p>This read {@code main.relativize(source).toString().replace('/', '.')}, which does nothing at all
         * wherever the separator is not {@code /}. A Windows {@code mvn clean install} failed here with
         * {@code NoClassDefFoundError: com/humanfactor/emf/repository/chaos/FaultInjectingPersistenceProvider}
         * {@code (wrong name: com\humanfactor\emf\repository\chaos\FaultInjectingPersistenceProvider)} — the
         * file found, the class present and compiled, and the name handed to {@code Class.forName} unusable. The
         * whole of {@code repository-server} and the twenty modules after it did not build.
         *
         * <p>Walking the path's own elements has no question of spelling in it, which is why
         * {@code RepoPaths.slashed} does the same thing for the same reason. {@code NoPathSpellingReachesALiteralTest}
         * now fails any method that relativizes a path and then reads the result as a string.
         */
        private String fullyQualified(Path source) {
            Path main = Path.of("src", "main", "java").toAbsolutePath().normalize();
            StringBuilder name = new StringBuilder();
            for (Path segment : main.relativize(source)) {
                if (name.length() > 0) {
                    name.append('.');
                }
                name.append(segment);
            }
            return name.substring(0, name.length() - ".java".length());
        }
    }

    /** Builds a history deep enough that the head is not itself the snapshot, then resolves it. */
    private static Project resolveHeadOf(PersistenceProvider provider) {
        VersioningEngine engine = new VersioningEngine(provider, 25);
        RepositoryService service = new RepositoryService(engine);
        String project = "which-path-" + (++dbSeq);

        VersionId head = engine.share(project, bookProject(), LOG).id();
        for (int i = 0; i < 5; i++) {
            head = service.commit(project, Branch.DEFAULT, head, setTitle("t" + i), LOG, null, null).id();
        }
        return engine.resolve(project, head);
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:which-path-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private static InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(BOOK, "Book"));
        return p;
    }

    private static ChangePackage setTitle(String value) {
        List<AbstractOperation> ops = List.of(new AttributeOperation(BOOK, "title", null, value));
        return new ChangePackage(ops, LOG);
    }
}
