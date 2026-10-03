package com.humanfactor.emf.repository.it.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.BoundedSnapshotCache;
import com.humanfactor.emf.repository.server.persistence.CachingPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@code VersioningEngine.resolve} ends by deep-copying the snapshot it has just decoded, and this establishes
 * whether anybody needs that copy (D-211).
 *
 * <pre>{@code
 * Version cursor = provider.version(projectId, ...);   // decoded here
 * ...
 * Project state = cursor.snapshot().state();           // state.copy()
 * }</pre>
 *
 * <p>{@code Snapshot.state()}'s javadoc says it copies because the snapshot "may be shared or reused", and
 * {@code stateOwned()} exists for the caller that owns it exclusively — naming this very case, "a
 * just-deserialized snapshot that is discarded immediately afterwards". So the question is not whether the copy
 * is expensive. It is <b>who it protects</b>, and the answer turns out to depend on which provider is wired.
 *
 * <p>Three things, because the decision needs all three: that the copy happens once per resolve, who it
 * protects under each provider, and what it costs. None of them is an inference.
 */
class WhoTheResolvedBaseIsCopiedForTest {

    private static int dbSeq;

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    /** Delegates everything and counts {@link #copy()}. */
    private static final class Counting implements Project {
        private final Project delegate;
        private final AtomicInteger copies;

        Counting(Project delegate, AtomicInteger copies) {
            this.delegate = delegate;
            this.copies = copies;
        }

        @Override
        public boolean contains(ModelElementId id) {
            return delegate.contains(id);
        }

        @Override
        public ModelElement element(ModelElementId id) {
            return delegate.element(id);
        }

        @Override
        public void addElement(ModelElement element) {
            delegate.addElement(element);
        }

        @Override
        public void removeElement(ModelElementId id) {
            delegate.removeElement(id);
        }

        @Override
        public Iterable<ModelElementId> elementIds() {
            return delegate.elementIds();
        }

        @Override
        public long structuralVersion() {
            return delegate.structuralVersion();
        }

        @Override
        public Project copy() {
            copies.incrementAndGet();
            return delegate.copy();
        }
    }

    private static Version snapshotBearing(Project state) {
        return new Version(VersionId.of("v0"), "trunk", 0, null, null,
                new ChangePackage(List.of(), new LogMessage("al", Instant.ofEpochSecond(0), "root")),
                Snapshot.restored(state, null));
    }

    /** A provider that answers {@code version} with {@code only} and nothing else. */
    private static PersistenceProvider answering(Version only) {
        return (PersistenceProvider) Proxy.newProxyInstance(
                PersistenceProvider.class.getClassLoader(),
                new Class<?>[] {PersistenceProvider.class},
                (proxy, method, args) -> {
                    if ("version".equals(method.getName())) {
                        return only;
                    }
                    if ("versionCount".equals(method.getName())) {
                        return 1;
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    return null;
                });
    }

    @Nested
    class The_copy_happens {

        /**
         * Once per resolve, on the snapshot the resolve itself just obtained.
         *
         * <p>A floor and a ceiling: zero would mean this whole question is moot, and more than one would mean
         * the copy is not the single one the source reads like.
         */
        @Test
        void exactly_once_per_resolve_of_a_snapshot_bearing_version() {
            AtomicInteger copies = new AtomicInteger();
            InMemoryProject real = new InMemoryProject();
            real.addElement(ModelElement.create(id("e"), "Track"));
            Version base = snapshotBearing(new Counting(real, copies));

            VersioningEngine engine = new VersioningEngine(answering(base));
            Project resolved = engine.resolve("library", VersionId.of("v0"));

            assertEquals(1, copies.get(), "resolve should deep-copy the snapshot exactly once");
            assertNotSame(real, resolved, "and hand back the copy, not the snapshot's own state");
            assertTrue(resolved.contains(id("e")), "the copy must be a faithful one");
        }
    }

    @Nested
    class And_who_it_protects {

        /**
         * Nobody, under the provider the product actually wires.
         *
         * <p>{@code EmbeddedServerLauncher} builds a plain {@link JdbcPersistenceProvider}. Each
         * {@code version} call decodes the blob afresh, so the {@code Version} a resolve holds — and the
         * snapshot inside it — is reachable from that resolve and from nothing else. The copy guards against a
         * sharer that does not exist, and the resolve drops the original the moment it returns.
         */
        @Test
        void nobody_under_the_plain_provider_the_product_wires() throws Exception {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider store = new JdbcPersistenceProvider(ds);
            store.createProject("library", snapshotBearing(withElements(50)));

            Version first = store.version("library", VersionId.of("v0"));
            Version second = store.version("library", VersionId.of("v0"));

            assertNotSame(first, second, "a plain provider decodes afresh, so nothing is shared");
            assertNotSame(first.snapshot().stateOwned(), second.snapshot().stateOwned(),
                    "and neither is the state inside it");
        }

        /**
         * A real sharer, under the caching provider — which is why {@code state()} copies by default.
         *
         * <p>This is the control, and it is the reason the fix cannot be a blind swap to
         * {@code stateOwned()}: {@code CachingPersistenceProvider.version} returns the <em>cached instance</em>
         * on a hit, so two resolves of one version would hand back the same object, and a caller that advanced
         * it in place — which is exactly what the commit path does — would corrupt the cache for everyone
         * after it. Whatever replaces the copy has to ask the provider whether it shares, rather than assume.
         */
        @Test
        void and_a_real_one_under_the_caching_provider_which_is_why_it_copies() throws Exception {
            DataSource ds = freshDatabase();
            PersistenceProvider store = new CachingPersistenceProvider(new JdbcPersistenceProvider(ds),
                new BoundedSnapshotCache(256L * 1024 * 1024));
            store.createProject("library", snapshotBearing(withElements(50)));

            Version first = store.version("library", VersionId.of("v0"));
            Version second = store.version("library", VersionId.of("v0"));

            assertSame(first, second, "the caching provider hands out one instance, so the copy is load-bearing");
        }
    }

    @Nested
    class And_what_it_costs {

        /**
         * One whole project's worth of allocation, reported rather than asserted against a threshold.
         *
         * <p>Measured with {@code getThreadAllocatedBytes}, which counts what the thread actually allocated
         * rather than what survived a GC — the right unit here, because the question is what a commit asks the
         * allocator for, and a threshold on it would be a machine-specific number pretending to be a claim.
         * The assertion is only the shape: copying a project allocates on the order of the project, and reading
         * it without copying allocates almost nothing.
         */
        @Test
        void about_as_much_as_the_project_itself() {
            Snapshot snapshot = Snapshot.restored(withElements(20_000), null);
            // Warm both paths so the figures are not a class-loading artefact.
            for (int i = 0; i < 2; i++) {
                snapshot.state();
                snapshot.stateOwned();
            }

            long copying = allocatedBy(() -> snapshot.state());
            long notCopying = allocatedBy(() -> snapshot.stateOwned());

            System.out.printf("%n==== resolve's final copy, 20,000 elements ====%n"
                    + "  state()      allocates %,d bytes%n"
                    + "  stateOwned() allocates %,d bytes%n"
                    + "  ratio        %.0fx%n",
                    copying, notCopying, (double) copying / Math.max(1, notCopying));

            assertTrue(copying > 1_000_000,
                    "copying 20,000 elements should allocate megabytes, not " + copying + " bytes");
            assertTrue(notCopying < copying / 100,
                    "reading without copying should be negligible beside it: " + notCopying + " vs " + copying);
        }

        private long allocatedBy(Runnable work) {
            com.sun.management.ThreadMXBean threads =
                    (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long id = Thread.currentThread().getId();
            long before = threads.getThreadAllocatedBytes(id);
            work.run();
            return threads.getThreadAllocatedBytes(id) - before;
        }
    }

    private static InMemoryProject withElements(int count) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < count; i++) {
            ModelElement e = ModelElement.create(id("e" + i), "Track");
            e.setAttribute("title", "A track title of a realistic length, number " + i);
            project.addElement(e);
        }
        return project;
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:owned-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }
}
