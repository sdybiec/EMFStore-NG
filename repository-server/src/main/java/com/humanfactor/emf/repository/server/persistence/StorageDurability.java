package com.humanfactor.emf.repository.server.persistence;

import java.util.List;
import java.util.ServiceLoader;

/**
 * Makes a datastore flush on write when the engine will not do it itself — the seam behind
 * {@code vellum.db.force-writes}.
 *
 * <h2>Why this exists</h2>
 * H2 issues no {@code fsync} while committing, at any {@code WRITE_DELAY}: the setting governs how promptly
 * bytes reach the operating system, not whether they reach the disk. So a file-backed H2 node survives a
 * process crash and loses every acknowledged commit to a power cut. Measured in
 * {@code H2PowerLossDurabilityTest}; the remedy and its cost are
 * {@code docs/design/the-forcing-filesystem.md}.
 *
 * <h2>Why it is an SPI rather than a class</h2>
 * The only way to make H2 flush is to interpose on its {@code FilePath} storage SPI, which means compiling
 * against H2. This module deliberately does not: its {@code pom.xml} carries H2 at <b>runtime</b> scope with a
 * comment saying the code touches only {@code java.sql}, because {@code repository-server} also serves
 * PostgreSQL and privileging one engine at compile time is how a portability claim quietly stops being true.
 *
 * <p>So the implementation lives in {@code repository-h2}, where an H2 dependency belongs, and is found here by
 * {@link ServiceLoader}. The same seam admits a PostgreSQL or SQLite provider without this module learning
 * anything about them.
 *
 * <h2>Absence is an error, not a default</h2>
 * {@link #required()} throws when the operator asked for forced writes and no provider is on the classpath.
 * Falling back to unforced writes would be the worst available behaviour: the deployment would run, acknowledge
 * commits, and lose them on a power cut, having been explicitly configured not to. <b>A durability setting that
 * can be silently ignored is worse than one that does not exist</b>, because it also removes the operator's
 * reason to look.
 */
public interface StorageDurability {

    /**
     * Whether this provider can force writes for {@code jdbcUrl}.
     *
     * <p>Narrow rather than broad: a provider that claimed every URL would silently do nothing for an engine it
     * does not understand, which is the failure {@link #required()} exists to prevent one level up.
     */
    boolean supports(String jdbcUrl);

    /**
     * Installs whatever interception the engine needs, and returns the URL to connect with.
     *
     * <p>Returning a rewritten URL rather than mutating global state alone is what keeps this usable from a
     * test: the caller can see what changed. Implementations must be <b>idempotent</b> — a launcher that
     * assembles two nodes in one JVM calls this twice.
     */
    String enableFor(String jdbcUrl);

    /** Every provider on the classpath, in {@link ServiceLoader} order. */
    static List<StorageDurability> available() {
        return ServiceLoader.load(StorageDurability.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
    }

    /**
     * The provider for {@code jdbcUrl}, or a failure naming what is missing.
     *
     * <p>The message is deliberately specific about the remedy. An operator who sets
     * {@code vellum.db.force-writes=true} and gets "no provider" has to guess; one who is told the artifact to
     * add does not.
     */
    static StorageDurability required(String jdbcUrl) {
        List<StorageDurability> providers = available();
        for (StorageDurability provider : providers) {
            if (provider.supports(jdbcUrl)) {
                return provider;
            }
        }
        throw new IllegalStateException(
                "vellum.db.force-writes is on and nothing can force writes for this datastore: " + jdbcUrl
                        + ". Providers on the classpath: " + (providers.isEmpty() ? "none" : providers.size())
                        + ". For a file-backed H2 URL add the repository-h2 artifact, which supplies one. "
                        + "Refusing to start rather than running unforced: the deployment asked for durability "
                        + "it would not have got, and would have found out on a power cut.");
    }
}
