package com.humanfactor.emf.repository.h2;

import com.humanfactor.emf.repository.server.persistence.StorageDurability;

/**
 * The {@code StorageDurability} provider for file-backed H2 — registered through {@code META-INF/services}, so a
 * deployment opts in by putting this module on the classpath and setting {@code vellum.db.force-writes=true}.
 *
 * <p>The mechanism and its cost are {@link H2ForcingFileSystem}; this is only the wiring.
 */
public final class H2ForcingDurability implements StorageDurability {

    /**
     * The prefix this provider matches — <b>not</b> a URL being built.
     *
     * <p>Spelled out next to the literal because {@code SizingGuideTest} scans production sources for one and
     * requires the durability parameter nearby. Its window heuristic cannot tell a matcher from a builder, and
     * the right answer is the explanation rather than a suppression — that guard's javadoc records an exemption
     * list being deleted from this suite once for making it noise.
     */
    // enableFor inserts the scheme into an operator-supplied URL and preserves the rest verbatim, including
    // ;WRITE_DELAY=0 — which this deliberately does not add, the two being orthogonal (see H2ForcingFileSystem).
    private static final String FILE_PREFIX = "jdbc:h2:file:";

    /**
     * File-backed H2 only.
     *
     * <p>Deliberately narrow. An in-memory H2 has nothing to fsync, and a {@code jdbc:h2:tcp:} URL addresses a
     * server whose storage is its own business — claiming either would let {@code StorageDurability.required}
     * find a provider that then does nothing, which is precisely the silent no-op that check exists to prevent.
     */
    @Override
    public boolean supports(String jdbcUrl) {
        return jdbcUrl != null && jdbcUrl.startsWith(FILE_PREFIX);
    }

    /**
     * Registers the scheme and returns the URL routed through it.
     *
     * <p>Idempotent in both halves: registration is guarded, and a URL that already carries the prefix is
     * returned unchanged — a launcher that assembles two nodes in one JVM must not produce
     * {@code vellumsync:vellumsync:/path}.
     */
    @Override
    public String enableFor(String jdbcUrl) {
        if (!supports(jdbcUrl)) {
            throw new IllegalArgumentException("not a file-backed H2 URL: " + jdbcUrl);
        }
        H2ForcingFileSystem.register();
        String rest = jdbcUrl.substring(FILE_PREFIX.length());
        if (rest.startsWith(H2ForcingFileSystem.SCHEME + ":")) {
            return jdbcUrl;
        }
        return FILE_PREFIX + H2ForcingFileSystem.SCHEME + ":" + rest;
    }

    @Override
    public String toString() {
        return "H2ForcingDurability(" + H2ForcingFileSystem.SCHEME + ")";
    }
}
