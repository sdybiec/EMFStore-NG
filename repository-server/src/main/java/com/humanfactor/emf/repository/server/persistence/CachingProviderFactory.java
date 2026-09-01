package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.config.Config;
import com.humanfactor.emf.repository.config.ConfigException;
import com.humanfactor.emf.repository.config.VellumConfigKeys;
import com.humanfactor.emf.repository.observability.ReuseDistanceProfiler;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.VersionCodec;

import java.util.Arrays;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Assembles the snapshot-cache tier from configuration, so turning the cache on/off, sizing its byte budget,
 * opting tenants out, and enabling the reuse-distance diagnostic are all <b>config changes</b> (the
 * {@code vellum.cache.*} keys, {@link VellumConfigKeys}) rather than code edits at the wiring site — closing
 * the gap between {@code docs/config-reference.md} and the schema. The <em>engine</em> (the {@link SnapshotCache}
 * implementation) is still a bind-time choice: swap {@link BoundedSnapshotCache} for a richer binding by
 * calling {@link #assemble(Config, PersistenceProvider, Function, VersionCodec, SnapshotCache)}.
 *
 * <p>Reads:
 * <ul>
 *   <li>{@code vellum.cache.enabled} (default {@code true}) — when {@code false}, returns the raw delegate;</li>
 *   <li>{@code vellum.cache.budget} (default {@code 256MB}) — the {@link BoundedSnapshotCache} byte budget;</li>
 *   <li>{@code vellum.cache.disabled-tenants} — a comma list of tenants whose projects bypass the cache
 *       (needs the {@code tenantOf} mapping; a set value with no mapping is a {@link ConfigException});</li>
 *   <li>{@code vellum.cache.reuse-profiler.sample-rate} (default {@code 0} = off) — attaches a
 *       {@link ReuseDistanceProfiler} sampling 1-in-N accesses when {@code > 0}.</li>
 * </ul>
 *
 * <p>The returned {@link Assembly} exposes the live cache and profiler (both {@code null} when the cache is
 * off) so the caller can export them:
 * <pre>{@code
 * var a = CachingProviderFactory.assemble(config, jdbcProvider, tenantOf);
 * if (a.cache() != null)    metrics.trackSnapshotCache(a.cache()::stats);
 * if (a.profiler() != null) metrics.trackReuseDistance(a.profiler());
 * RepositoryService svc = new RepositoryService(a.provider());
 * }</pre>
 */
public final class CachingProviderFactory {

    private CachingProviderFactory() {
    }

    /**
     * The assembled provider plus the live cache and profiler behind it, for metrics wiring. {@code cache} and
     * {@code profiler} are {@code null} when the cache is disabled (then {@code provider} is the raw delegate);
     * {@code profiler} is {@code null} when the reuse-distance diagnostic is off.
     */
    public record Assembly(PersistenceProvider provider, SnapshotCache cache, ReuseDistanceProfiler profiler) {
    }

    /**
     * The four {@code vellum.cache.*} values, read once and carried as data.
     *
     * <p>This exists so the launcher can hold the cache settings the same way it holds every other tunable — as
     * typed fields on its own config — without either duplicating the key names or having to keep a raw
     * {@link Config} alive to hand back here. {@link #settingsFrom} is the <b>only</b> place these four keys are
     * interpreted; everything else takes this record, so the launcher and a direct caller cannot disagree about
     * what {@code vellum.cache.budget} means.
     */
    public record Settings(boolean enabled, long budgetBytes, Set<String> disabledTenants,
                           int reuseProfilerSampleRate) {

        public Settings {
            disabledTenants = disabledTenants == null ? Set.of() : Set.copyOf(disabledTenants);
        }

        /** Cache on, 256MB, no tenant opted out, profiler off — what an unconfigured node gets. */
        public static Settings defaults() {
            return new Settings(true, 256L * 1024 * 1024, Set.of(), 0);
        }
    }

    /** Reads the {@code vellum.cache.*} keys. The one place their names and defaults are interpreted. */
    public static Settings settingsFrom(Config config) {
        return new Settings(
                config.getBoolean(VellumConfigKeys.CACHE_ENABLED, true),
                config.getBytes(VellumConfigKeys.CACHE_BUDGET, 256L * 1024 * 1024),
                parseCsv(config.get(VellumConfigKeys.CACHE_DISABLED_TENANTS, null)),
                config.getInt(VellumConfigKeys.CACHE_REUSE_PROFILER_SAMPLE_RATE, 0));
    }

    /** Assembles with the default weigher ({@link BinaryVersionCodec}) and the default {@link BoundedSnapshotCache}. */
    public static Assembly assemble(Config config, PersistenceProvider delegate, Function<String, String> tenantOf) {
        return assemble(config, delegate, tenantOf, new BinaryVersionCodec(), null);
    }

    /** Assembles from already-read {@link Settings} — the path the launcher takes. */
    public static Assembly assemble(Settings settings, PersistenceProvider delegate,
                                    Function<String, String> tenantOf) {
        return assemble(settings, delegate, tenantOf, new BinaryVersionCodec(), null);
    }

    /** Assembles with a custom weigher and the default {@link BoundedSnapshotCache}. */
    public static Assembly assemble(Config config, PersistenceProvider delegate,
                                    Function<String, String> tenantOf, VersionCodec weightCodec) {
        return assemble(config, delegate, tenantOf, weightCodec, null);
    }

    /**
     * Assembles the caching provider from {@code config}.
     *
     * @param cacheOverride a pre-built {@link SnapshotCache} to use instead of the default
     *                      {@link BoundedSnapshotCache} — the seam for binding a richer engine (e.g. Caffeine);
     *                      when non-null it is sized by the deployment, and {@code vellum.cache.budget} is
     *                      applied via {@link SnapshotCache#resize(long)} if the impl supports it.
     */
    public static Assembly assemble(Config config, PersistenceProvider delegate, Function<String, String> tenantOf,
                                    VersionCodec weightCodec, SnapshotCache cacheOverride) {
        return assemble(settingsFrom(config), delegate, tenantOf, weightCodec, cacheOverride);
    }

    /** Assembles from already-read {@link Settings}; every other overload funnels here. */
    public static Assembly assemble(Settings settings, PersistenceProvider delegate,
                                    Function<String, String> tenantOf, VersionCodec weightCodec,
                                    SnapshotCache cacheOverride) {
        if (!settings.enabled()) {
            return new Assembly(delegate, null, null); // cache off — run the store directly
        }

        long budget = settings.budgetBytes();
        SnapshotCache cache = cacheOverride != null ? applyBudget(cacheOverride, budget)
                : new BoundedSnapshotCache(budget);
        CachingPersistenceProvider caching = new CachingPersistenceProvider(delegate, cache, weightCodec);

        Set<String> disabled = settings.disabledTenants();
        if (!disabled.isEmpty()) {
            if (tenantOf == null) {
                throw new ConfigException(VellumConfigKeys.CACHE_DISABLED_TENANTS
                        + " lists tenants but no tenant mapping (tenantOf) was provided to the factory");
            }
            caching.withCachePolicy(p -> !disabled.contains(tenantOf.apply(p)));
        }

        ReuseDistanceProfiler profiler = null;
        if (settings.reuseProfilerSampleRate() > 0) {
            // shadow = 8× budget
            profiler = new ReuseDistanceProfiler(budget, 8L * budget, settings.reuseProfilerSampleRate());
            caching.withReuseProfiler(profiler);
        }

        return new Assembly(caching, cache, profiler);
    }

    /** Applies the configured budget to a bound cache when it supports runtime resize; otherwise leaves it as sized. */
    private static SnapshotCache applyBudget(SnapshotCache cache, long budget) {
        try {
            cache.resize(budget);
        } catch (UnsupportedOperationException ignored) {
            // a fixed-size binding keeps its own budget; the deployment sized it deliberately
        }
        return cache;
    }

    private static Set<String> parseCsv(String value) {
        if (value == null || value.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }
}
