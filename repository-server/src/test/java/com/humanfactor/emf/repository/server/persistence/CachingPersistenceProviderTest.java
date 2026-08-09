package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The caching decorator: repeat reads/resolves are served from the cache, remove invalidates, resolve stays correct. */
class CachingPersistenceProviderTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("t", Instant.EPOCH, "m");

    private InMemoryProject book(String title) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(BOOK, "Book");
        e.setAttribute("title", title);
        p.addElement(e);
        return p;
    }

    private ChangePackage retitle(String to) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, to)), log);
    }

    /** Counts {@code version()} calls that actually reach the backing store. */
    private static final class CountingProvider implements PersistenceProvider {
        private final PersistenceProvider delegate;
        final AtomicInteger versionCalls = new AtomicInteger();

        CountingProvider(PersistenceProvider delegate) {
            this.delegate = delegate;
        }

        @Override
        public Version version(String projectId, VersionId id) {
            versionCalls.incrementAndGet();
            return delegate.version(projectId, id);
        }

        @Override public boolean hasProject(String p) { return delegate.hasProject(p); }
        @Override public List<String> projectIds() { return delegate.projectIds(); }
        @Override public void createProject(String p, Version root) { delegate.createProject(p, root); }
        @Override public void deleteProject(String p) { delegate.deleteProject(p); }
        @Override public void append(String p, Version v) { delegate.append(p, v); }
        @Override public void remove(String p, VersionId id) { delegate.remove(p, id); }
        @Override public List<Version> versions(String p) { return delegate.versions(p); }
        @Override public int versionCount(String p) { return delegate.versionCount(p); }
        @Override public List<Branch> branches(String p) { return delegate.branches(p); }
        @Override public Branch branch(String p, String n) { return delegate.branch(p, n); }
        @Override public void addBranch(String p, Branch b) { delegate.addBranch(p, b); }
        @Override public void setBranchHead(String p, String n, VersionId h) { delegate.setBranchHead(p, n, h); }
    }

    private record Fixture(CountingProvider counting, CachingPersistenceProvider caching, VersioningEngine engine) {
    }

    /** A caching provider over a counting store, with history v0..v4 (title a→…→d), snapshot only at v0. */
    private Fixture seeded() {
        CountingProvider counting = new CountingProvider(new InMemoryPersistenceProvider());
        CachingPersistenceProvider caching = new CachingPersistenceProvider(counting, new BoundedSnapshotCache(10_000_000));
        VersioningEngine engine = new VersioningEngine(caching, 1_000); // wide interval → head replays from v0
        engine.share("p", book("a"), log);
        for (String t : List.of("b", "c", "d")) {
            engine.commit("p", Branch.DEFAULT, retitle(t), log);
        }
        return new Fixture(counting, caching, engine);
    }

    @Test
    void repeatReadIsServedFromCache() {
        Fixture f = seeded();
        VersionId v0 = f.engine.requireBranch("p", Branch.DEFAULT).head(); // any live id works
        int before = f.counting.versionCalls.get();

        Version first = f.caching.version("p", v0);
        Version second = f.caching.version("p", v0);

        assertSame(first, second, "the hit returns the same cached instance");
        assertEquals(1, f.counting.versionCalls.get() - before, "only the first read reaches the store");
        assertTrue(f.caching.cache().stats().hits() >= 1);
    }

    @Test
    void repeatResolveMakesNoStoreReads() {
        Fixture f = seeded();
        VersionId head = f.engine.requireBranch("p", Branch.DEFAULT).head();

        f.engine.resolve("p", head); // first resolve populates the cache (walks head → v0)
        int before = f.counting.versionCalls.get();
        var again = f.engine.resolve("p", head);

        assertEquals(0, f.counting.versionCalls.get() - before, "a repeat resolve is fully cache-served");
        assertEquals("d", again.element(BOOK).getAttribute("title"), "cached resolve is still correct");
    }

    @Test
    void removeInvalidatesTheCachedVersion() {
        Fixture f = seeded();
        VersionId anId = f.caching.versions("p").get(1).id(); // some interior version
        f.caching.version("p", anId);                          // cache it
        assertNotNull(f.caching.cache().get("p", anId), "cached before remove");

        f.caching.remove("p", anId);
        assertNull(f.caching.cache().get("p", anId), "remove must evict the pruned version from the cache");
    }

    @Test
    void feedsTheReuseProfilerFromTheAccessStream() {
        CachingPersistenceProvider caching = new CachingPersistenceProvider(
                new InMemoryPersistenceProvider(), new BoundedSnapshotCache(10_000_000));
        var profiler = new com.humanfactor.emf.repository.observability.ReuseDistanceProfiler(
                1_000_000, 8_000_000, 1);
        caching.withReuseProfiler(profiler);
        VersioningEngine engine = new VersioningEngine(caching, 1_000);
        engine.share("p", book("a"), log);
        for (String t : List.of("b", "c", "d")) {
            engine.commit("p", Branch.DEFAULT, retitle(t), log);
        }
        VersionId head = engine.requireBranch("p", Branch.DEFAULT).head();

        engine.resolve("p", head); // first pass — every version cold
        engine.resolve("p", head); // second pass — every version reused

        assertTrue(profiler.coldAccesses() > 0, "the first resolve records cold accesses");
        assertTrue(profiler.distances().count() > 0, "the repeat resolve records finite reuse distances");
    }

    @Test
    void perTenantPolicyBypassesTheCacheForOptedOutProjects() {
        CountingProvider counting = new CountingProvider(new InMemoryPersistenceProvider());
        CachingPersistenceProvider caching = new CachingPersistenceProvider(counting, new BoundedSnapshotCache(10_000_000))
                .withCachePolicy(projectId -> projectId.equals("keep")); // "sensitive" tenant opts out
        VersioningEngine engine = new VersioningEngine(caching, 1_000);
        VersionId keepHead = engine.share("keep", book("a"), log).id();
        VersionId sensHead = engine.share("sensitive", book("a"), log).id();

        // The opted-out project is never cached: every read reaches the store, nothing is retained.
        int before = counting.versionCalls.get();
        caching.version("sensitive", sensHead);
        caching.version("sensitive", sensHead);
        assertEquals(2, counting.versionCalls.get() - before, "opted-out project bypasses the cache every time");
        assertNull(caching.cache().get("sensitive", sensHead), "no plaintext version is retained for the opted-out tenant");

        // The cached project behaves normally.
        before = counting.versionCalls.get();
        caching.version("keep", keepHead);
        caching.version("keep", keepHead);
        assertEquals(1, counting.versionCalls.get() - before, "cached project serves the repeat read from memory");
    }

    @Test
    void resolvesAreIndependentCopiesThroughTheCache() {
        Fixture f = seeded();
        VersionId head = f.engine.requireBranch("p", Branch.DEFAULT).head();

        var one = f.engine.resolve("p", head);
        var two = f.engine.resolve("p", head);
        one.element(BOOK).setAttribute("title", "mutated-locally");

        assertEquals("d", two.element(BOOK).getAttribute("title"),
                "mutating one materialized copy must not affect another (snapshot state is copied per resolve)");
    }
}
