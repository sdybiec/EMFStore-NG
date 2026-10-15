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
 * implement the interface removes the capability for everything underneath it</b>. Two production decorators do
 * not implement it, and one of them — {@link CachingPersistenceProvider} — is on by default
 * ({@code vellum.cache.enabled=true}, see {@code docs/snapshot-cache.md}). So the documented default
 * configuration takes the eager path on every resolve, which is the opposite of what phase 6 was built for.
 *
 * <p><b>That is partly deliberate and partly not, and the distinction is why this is a test rather than a fix.</b>
 * {@code JdbcPersistenceProvider.lazySnapshotAt} says in as many words that the lazy read is "deliberately not
 * cached — see {@code CachingPersistenceProvider}, which does not implement this capability at all", and the
 * reason is real: that read is a fresh {@code SELECT data}, so routing it through the cache would trade a memory
 * hit for a blob fetch per resolve. What was never written down is the <em>consequence</em> — the operator guide
 * explains how to size the cache and never mentions that enabling it changes how a resolve obtains state.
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
        void materialises_the_whole_project_when_the_snapshot_cache_is_in_front_of_it() {
            JdbcPersistenceProvider jdbc = new JdbcPersistenceProvider(freshDatabase());
            CachingPersistenceProvider cached =
                    new CachingPersistenceProvider(jdbc, new BoundedSnapshotCache(64L * 1024 * 1024));

            // Asked of the class rather than with `instanceof`, and not for style: the decorator is final, so
            // javac rejects `cached instanceof LazySnapshotReads` as a provably impossible cast. The compiler
            // states the fact more strongly than this test can — the capability is unreachable through this
            // type by construction, not by configuration.
            assertFalse(LazySnapshotReads.class.isAssignableFrom(CachingPersistenceProvider.class),
                    "the decorator does not implement the capability, so the engine's probe misses it");
            assertTrue(jdbc.readsSnapshotsLazily(),
                    "and the store underneath is still perfectly able to serve it");

            assertInstanceOf(InMemoryProject.class, resolveHeadOf(cached),
                    "so the eager path runs: a full decode and a deep copy, on every resolve. This is the "
                            + "documented default (vellum.cache.enabled=true) and it is what this test exists "
                            + "to make visible rather than to endorse");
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
                // Does not, and the consequence is the subject of this test class: on by default, so the default
                // deployment resolves eagerly. Deliberate as a mechanism (the lazy read is a fresh SELECT and is
                // not cached), undecided as a trade.
                "CachingPersistenceProvider", false,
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

        private String fullyQualified(Path source) {
            Path main = Path.of("src", "main", "java").toAbsolutePath().normalize();
            String relative = main.relativize(source).toString();
            return relative.substring(0, relative.length() - ".java".length()).replace('/', '.');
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
