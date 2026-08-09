package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.config.Config;
import com.humanfactor.emf.repository.config.ConfigException;
import com.humanfactor.emf.repository.config.ConfigSource;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The config-driven cache assembly: {@code vellum.cache.*} keys decide enablement, budget, opt-out, and diagnostics. */
class CachingProviderFactoryTest {

    private static final long MB = 1024L * 1024;

    private Config config(Map<String, String> map) {
        return Config.of(ConfigSource.map(map));
    }

    @Test
    void disabledReturnsTheRawDelegate() {
        InMemoryPersistenceProvider delegate = new InMemoryPersistenceProvider();
        var a = CachingProviderFactory.assemble(config(Map.of("vellum.cache.enabled", "false")), delegate, null);

        assertSame(delegate, a.provider(), "cache off → the store runs directly");
        assertNull(a.cache(), "no cache when disabled");
        assertNull(a.profiler(), "no profiler when disabled");
    }

    @Test
    void defaultAssemblesABoundedCacheAt256MB() {
        var a = CachingProviderFactory.assemble(config(Map.of()), new InMemoryPersistenceProvider(), null);

        assertInstanceOf(CachingPersistenceProvider.class, a.provider());
        var cache = assertInstanceOf(BoundedSnapshotCache.class, a.cache());
        assertEquals(256 * MB, cache.budgetBytes(), "default budget is 256MB");
        assertNull(a.profiler(), "reuse profiler off by default");
    }

    @Test
    void budgetIsParsedFromConfig() {
        var a = CachingProviderFactory.assemble(config(Map.of("vellum.cache.budget", "64MB")),
                new InMemoryPersistenceProvider(), null);
        assertEquals(64 * MB, ((BoundedSnapshotCache) a.cache()).budgetBytes());
    }

    @Test
    void sampleRateEnablesTheReuseProfiler() {
        var a = CachingProviderFactory.assemble(config(Map.of("vellum.cache.reuse-profiler.sample-rate", "4")),
                new InMemoryPersistenceProvider(), null);
        assertNotNull(a.profiler(), "a positive sample rate attaches the diagnostic");
    }

    @Test
    void disabledTenantsBypassTheCache() {
        InMemoryPersistenceProvider delegate = new InMemoryPersistenceProvider();
        Function<String, String> tenantOf = projectId -> projectId.startsWith("sec-") ? "sensitive" : "acme";
        var a = CachingProviderFactory.assemble(
                config(Map.of("vellum.cache.disabled-tenants", "sensitive")), delegate, tenantOf);

        // Seed a project for each tenant through the assembled provider.
        VersioningEngine engine = new VersioningEngine(a.provider(), 1_000);
        VersionId secHead = engine.share("sec-1", book("a"), log).id();
        VersionId okHead = engine.share("ok-1", book("a"), log).id();

        // Sensitive tenant's project is never cached; acme's is.
        a.provider().version("sec-1", secHead);
        a.provider().version("sec-1", secHead);
        assertNull(a.cache().get("sec-1", secHead), "opted-out tenant retains no cached plaintext");

        a.provider().version("ok-1", okHead);
        assertNotNull(a.cache().get("ok-1", okHead), "non-opted-out tenant caches normally");
    }

    @Test
    void disabledTenantsWithoutAMappingIsAConfigError() {
        ConfigException e = assertThrows(ConfigException.class, () -> CachingProviderFactory.assemble(
                config(Map.of("vellum.cache.disabled-tenants", "sensitive")),
                new InMemoryPersistenceProvider(), null));
        assertTrue(e.getMessage().contains("vellum.cache.disabled-tenants"), e.getMessage());
    }

    @Test
    void aBoundCacheOverrideIsUsedAndRebudgetedFromConfig() {
        BoundedSnapshotCache override = new BoundedSnapshotCache(1_000); // deployment-sized
        var a = CachingProviderFactory.assemble(config(Map.of("vellum.cache.budget", "32MB")),
                new InMemoryPersistenceProvider(), null, new com.humanfactor.emf.repository.server.codec.BinaryVersionCodec(),
                override);

        assertSame(override, a.cache(), "the bound engine is used instead of the default");
        assertEquals(32 * MB, override.budgetBytes(), "config budget is applied to a resizable override");
    }

    // ---- fixtures -------------------------------------------------------------

    private static final ModelElementId BOOK = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("t", Instant.EPOCH, "m");

    private InMemoryProject book(String title) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(BOOK, "Book");
        e.setAttribute("title", title);
        p.addElement(e);
        return p;
    }
}
