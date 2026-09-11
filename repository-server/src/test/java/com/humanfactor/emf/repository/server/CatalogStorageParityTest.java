package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.chaos.FaultInjectingPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.BoundedSnapshotCache;
import com.humanfactor.emf.repository.server.persistence.CachingPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;

/**
 * The server-wide metamodel catalog behaves the same on every provider that ships.
 *
 * <h2>What this was</h2>
 * {@code PersistenceProvider} declares the five catalog methods as {@code default}s that return empty — a
 * convenience so a minimal provider need not implement them. {@link JdbcPersistenceProvider} never overrode
 * them. So on a <b>durable</b> node a client published a metamodel, got {@code ""} back where a content hash
 * was promised, and every later read returned nothing: no exception, no log line, no failing test. The retention
 * sweep's catalog GC reported reclaiming zero, truthfully, because there was nothing stored to reclaim.
 *
 * <p>It stayed invisible because every catalog test in the repository ran against
 * {@link InMemoryPersistenceProvider} — the one substrate where the feature worked. The tests were not weak
 * about the catalog; they were about a different provider than the one a deployment uses.
 *
 * <p>{@link FaultInjectingPersistenceProvider} had the same hole for a different reason: it is a
 * <em>decorator</em>, and a decorator that does not override a method inherits the interface default rather
 * than delegating. Wrapping a working provider in it silently disabled the catalog.
 *
 * <h2>Why a parity test rather than a JDBC test</h2>
 * The defect was not "JDBC is wrong", it was "these two disagree and nothing compared them". So the cases run
 * the same script against each provider, and {@link #everyCatalogMethodIsOverriddenByEveryShippedProvider()}
 * catches the next one by construction: add a sixth catalog method, or a seventh provider, and forgetting to
 * implement it fails here rather than on a customer's durable node.
 */
class CatalogStorageParityTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private static final byte[] ECORE = "<ecore:EPackage nsURI='http://vellum/lib'/>".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OTHER = "<ecore:EPackage nsURI='http://vellum/other'/>".getBytes(StandardCharsets.UTF_8);
    private static final String NS = "http://vellum/lib";

    private static JdbcPersistenceProvider jdbc() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:catalog-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        return new JdbcPersistenceProvider(ds);
    }

    private static List<PersistenceProvider> shippedProviders() {
        return List.of(new InMemoryPersistenceProvider(), jdbc(),
                new FaultInjectingPersistenceProvider(new InMemoryPersistenceProvider()),
                // The caching decorator was missing from this list, under a method name and four test names that
                // all say "every shipped provider". Four implement PersistenceProvider; this named three, and
                // nothing reconciled the list against the implementations — see
                // theShippedListNamesEveryImplementation below, which now fails the day a fifth is written.
                //
                // It is the omission that mattered most, for two reasons. It is the only provider whose failure
                // mode is STALENESS rather than absence, so `repointingANamespaceAtNewBytes…` and
                // `theCatalogGarbageCollects…` are precisely the behaviours a cache can get wrong while every
                // method is present and delegating. And it is the one provider that has actually committed the
                // defect `everyCatalogMethodIsOverriddenByEveryShippedProvider` exists to catch: wrapping the
                // provider once dropped per-project metamodel content and the whole catalog — seven
                // capabilities, no compiler error, no warning. `CachingProviderDelegationTest` covers that
                // structurally; nothing covered its catalog BEHAVIOUR.
                new CachingPersistenceProvider(new InMemoryPersistenceProvider(), new BoundedSnapshotCache(1 << 20)));
    }

    /**
     * The list above is a completeness claim — {@code shippedProviders}, and four test names that say "on every
     * provider" — so it is reconciled against the implementations rather than maintained by hand and trusted.
     *
     * <p>It was maintained by hand and trusted, and it was wrong: four classes implement
     * {@code PersistenceProvider} and the list named three. Nothing reconciled them, so
     * {@code everyCatalogMethodIsOverriddenByEveryShippedProvider} — whose whole job is to catch a provider
     * inheriting the interface default that "stores nothing and reports success" — was making that claim about
     * three quarters of the providers, under a name that read as all of them.
     *
     * <p>A source scan rather than a classpath scan, because the question is about what the repository
     * <em>declares</em>, and a classpath scan answers only for the jars this module happens to resolve.
     */
    @Test
    void theShippedListNamesEveryImplementation() throws IOException {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath().getParent();
        List<String> declared = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(root)) {
            for (Path java : tree.filter(f -> f.toString().endsWith("PersistenceProvider.java"))
                    .filter(f -> f.toString().replace('\\', '/').contains("/src/main/java/"))
                    .filter(f -> !f.toString().replace('\\', '/').contains("/target/"))
                    .toList()) {
                String body = Files.readString(java, StandardCharsets.UTF_8);
                String name = java.getFileName().toString().replace(".java", "");
                if (body.contains("implements PersistenceProvider") || body.contains(", PersistenceProvider")) {
                    declared.add(name);
                }
            }
        }
        assertTrue(declared.size() >= 3,
                "the source scan found " + declared.size() + " PersistenceProvider implementation(s), so this "
                        + "reconciliation read almost nothing — check the walk before believing it");
        List<String> named = shippedProviders().stream().map(p -> p.getClass().getSimpleName()).sorted().toList();
        List<String> missing = declared.stream().filter(d -> !named.contains(d)).sorted().toList();
        assertEquals(List.of(), missing,
                "these PersistenceProvider implementations are not in shippedProviders(), so every check in this "
                        + "class that says \"on every provider\" silently excludes them: " + missing
                        + " (named: " + named + ")");
    }

    /** Publish, read back, and read the hash — the whole point of the catalog, on each provider in turn. */
    @Test
    void aPublishedMetamodelReadsBackOnEveryProvider() {
        for (PersistenceProvider provider : shippedProviders()) {
            String where = provider.getClass().getSimpleName();

            String hash = provider.putCatalogMetamodel(NS, ECORE);

            assertTrue(hash != null && !hash.isBlank(),
                    where + " answered no content hash — the interface default returns \"\", which is what a "
                            + "provider that never implemented this looks like from the outside");
            assertArrayEquals(ECORE, provider.catalogMetamodel(NS).orElse(null),
                    where + " stored a metamodel and served nothing back");
            assertEquals(hash, provider.catalogMetamodelHash(NS).orElse(null), where + " lost the content hash");
            assertEquals(Set.of(NS), provider.catalogNsUris(), where + " does not list the namespace it holds");
        }
    }

    /** Identical bytes dedupe to one address; different bytes get a different one. */
    @Test
    void theCatalogIsContentAddressedOnEveryProvider() {
        for (PersistenceProvider provider : shippedProviders()) {
            String where = provider.getClass().getSimpleName();

            String first = provider.putCatalogMetamodel(NS, ECORE);
            assertEquals(first, provider.putCatalogMetamodel(NS, ECORE),
                    where + " gave the same bytes two addresses, so a republish is not idempotent");
            assertEquals(first, provider.putCatalogMetamodel("http://vellum/alias", ECORE),
                    where + " gave the same bytes two addresses under two namespaces");
            assertTrue(!first.equals(provider.putCatalogMetamodel("http://vellum/other", OTHER)),
                    where + " gave different bytes the same address");
        }
    }

    /**
     * Repointing a namespace at new bytes updates the pointer and keeps both blobs, on every provider.
     *
     * <p>This is the branch the upsert rewrite introduced and the one the old {@code MERGE INTO … KEY (…)} was
     * doing implicitly. The other republish cases here write the <em>same</em> hash back, so they pass whether
     * or not the update half works at all — only a changed value distinguishes "the row was updated" from "the
     * row was already right". A fix whose new branch no test enters is the defect this class was written for,
     * one layer along.
     */
    @Test
    void repointingANamespaceAtNewBytesUpdatesThePointerOnEveryProvider() {
        for (PersistenceProvider provider : shippedProviders()) {
            String where = provider.getClass().getSimpleName();

            String first = provider.putCatalogMetamodel(NS, ECORE);
            String second = provider.putCatalogMetamodel(NS, OTHER);

            assertTrue(!first.equals(second), where + " gave two different metamodels the same address");
            assertEquals(second, provider.catalogMetamodelHash(NS).orElse(null),
                    where + " left the namespace pointing at the metamodel it replaced");
            assertArrayEquals(OTHER, provider.catalogMetamodel(NS).orElse(null),
                    where + " served the superseded bytes after a republish");
            assertEquals(Set.of(NS), provider.catalogNsUris(),
                    where + " duplicated the namespace instead of repointing it");
        }
    }

    /** The GC drops what nothing references, and keeps what something does. */
    @Test
    void theCatalogGarbageCollectsOnEveryProvider() {
        for (PersistenceProvider provider : shippedProviders()) {
            String where = provider.getClass().getSimpleName();
            provider.putCatalogMetamodel(NS, ECORE);
            provider.putCatalogMetamodel("http://vellum/other", OTHER);

            int reclaimed = provider.retainCatalogMetamodels(Set.of(NS));

            assertEquals(1, reclaimed, where + " reclaimed the wrong number of unreferenced metamodels");
            assertEquals(Set.of(NS), provider.catalogNsUris(), where + " kept a namespace nothing references");
            assertArrayEquals(ECORE, provider.catalogMetamodel(NS).orElse(null),
                    where + " collected a metamodel that is still referenced");
        }
    }

    /**
     * Every catalog method is overridden by every provider that ships — the floor, and the actual repair.
     *
     * <p>The defect was an interface default silently standing in for an implementation, so the durable check is
     * structural: no shipped provider may inherit one. A sixth catalog method, or a new provider, fails here on
     * the commit that adds it, which is the only place this class of gap is cheap to find.
     */
    @Test
    void everyCatalogMethodIsOverriddenByEveryShippedProvider() {
        List<String> inherited = new ArrayList<>();
        List<Method> catalogMethods = new ArrayList<>();
        for (Method m : PersistenceProvider.class.getDeclaredMethods()) {
            if (m.getName().toLowerCase().contains("catalog")) {
                catalogMethods.add(m);
            }
        }
        for (PersistenceProvider provider : shippedProviders()) {
            for (Method declared : catalogMethods) {
                try {
                    Method actual = provider.getClass().getMethod(declared.getName(), declared.getParameterTypes());
                    if (actual.getDeclaringClass().isInterface()) {
                        inherited.add(provider.getClass().getSimpleName() + " inherits the default "
                                + declared.getName() + "(), which stores nothing and reports success");
                    }
                } catch (NoSuchMethodException impossible) {
                    throw new AssertionError("a provider does not implement " + declared, impossible);
                }
            }
        }

        assertTrue(inherited.isEmpty(),
                inherited.size() + " catalog method(s) fall through to an interface default that silently does "
                        + "nothing:\n  " + String.join("\n  ", inherited));
        assertEquals(5, catalogMethods.size(),
                "expected the five catalog methods to be found on PersistenceProvider; got "
                        + catalogMethods.size() + ". A different number means this scan is looking at the wrong "
                        + "surface, and a scan that finds none would pass the assertion above vacuously.");
    }
}
