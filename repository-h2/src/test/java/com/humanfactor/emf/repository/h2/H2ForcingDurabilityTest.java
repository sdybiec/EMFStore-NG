package com.humanfactor.emf.repository.h2;

import com.humanfactor.emf.repository.server.persistence.StorageDurability;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The wiring around {@link H2ForcingFileSystem}: discovery, URL rewriting, and that it actually fsyncs.
 *
 * <p>Whether forcing every write is <em>sufficient</em> for power-loss durability is not asked here — that
 * needs a simulated power cut and is answered in {@code ForcingFilesystemDurabilityTest}, which drives this
 * class through the power-cut harness. This file covers the parts that would make that measurement moot by
 * being wrong: a provider nothing can find, a URL rewritten twice, or a filesystem that is registered and never
 * reached.
 */
class H2ForcingDurabilityTest {

    @TempDir
    Path dir;

    private final StorageDurability provider = new H2ForcingDurability();

    private String fileUrl(String name) {
        return "jdbc:h2:file:" + dir.resolve(name).toAbsolutePath() + ";DB_CLOSE_ON_EXIT=FALSE;TRACE_LEVEL_FILE=0";
    }

    @Test
    void theProviderIsDiscoverableThroughTheServiceLoader() {
        List<StorageDurability> found = StorageDurability.available();
        assertTrue(found.stream().anyMatch(p -> p instanceof H2ForcingDurability),
                "no H2ForcingDurability among " + found + " — the META-INF/services entry is the only thing "
                        + "connecting this module to the launcher, and nothing else would notice it missing");
    }

    /**
     * {@code required} finds this provider for a file-backed H2 URL.
     *
     * <p>The launcher's whole contract runs through that static, so testing the interface rather than the class
     * is the point: it is what a deployment actually calls.
     */
    @Test
    void theLauncherPathResolvesThisProviderForAFileBackedH2Url() {
        assertNotNull(StorageDurability.required(fileUrl("resolve")));
    }

    /**
     * Support is narrow, and deliberately so.
     *
     * <p>A provider that claimed in-memory or TCP URLs would satisfy {@code required} and then force nothing —
     * the silent no-op that check exists to rule out. An in-memory store has no disk to sync; a {@code tcp:} URL
     * addresses a server whose storage is its own business.
     */
    @Test
    void inMemoryAndServerUrlsAreNotClaimed() {
        assertFalse(provider.supports("jdbc:h2:mem:test"));
        assertFalse(provider.supports("jdbc:h2:tcp://localhost/~/test"));
        assertFalse(provider.supports("jdbc:postgresql://localhost:5432/vellum"));
        assertFalse(provider.supports(null));
        assertThrows(IllegalArgumentException.class, () -> provider.enableFor("jdbc:h2:mem:test"));
    }

    @Test
    void theUrlIsRewrittenThroughTheScheme() {
        String url = fileUrl("rewrite");
        String forced = provider.enableFor(url);

        assertTrue(forced.startsWith("jdbc:h2:file:" + H2ForcingFileSystem.SCHEME + ":"),
                "expected the scheme prefix, got " + forced);
        assertTrue(forced.endsWith(";DB_CLOSE_ON_EXIT=FALSE;TRACE_LEVEL_FILE=0"),
                "the rewrite dropped the URL's settings: " + forced);
        assertTrue(H2ForcingFileSystem.isRegistered(), "enableFor did not register the scheme");
    }

    /**
     * Rewriting twice is a no-op, and registering twice is too.
     *
     * <p>A launcher that assembles two nodes in one JVM calls this twice. Without the guard the second URL
     * would be {@code vellumsync:vellumsync:/path}, which H2 resolves to a scheme that does not exist — a
     * failure at the second node only, which is the kind that reaches production.
     */
    @Test
    void enablingIsIdempotent() {
        String url = fileUrl("idempotent");
        String once = provider.enableFor(url);
        String twice = provider.enableFor(once);

        assertEquals(once, twice, "a second enableFor double-prefixed the URL");
        H2ForcingFileSystem.register();
        H2ForcingFileSystem.register();
        assertTrue(H2ForcingFileSystem.isRegistered());
    }

    /**
     * <b>The one that matters here: a database opened through the scheme actually forces.</b>
     *
     * <p>Everything above could pass with a filesystem that registers, rewrites, and then delegates without
     * ever syncing. The counter is what separates <em>configured</em> from <em>engaged</em>, and it is asserted
     * against a real H2 database doing real work rather than against a hand-driven channel.
     */
    @Test
    void aDatabaseOpenedThroughTheSchemeForcesEveryWrite() throws Exception {
        String forced = provider.enableFor(fileUrl("forces"));
        long before = H2ForcingFileSystem.forcedWrites();

        try (Connection c = DriverManager.getConnection(forced, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (id INT PRIMARY KEY, data VARCHAR)");
            for (int i = 0; i < 10; i++) {
                st.execute("INSERT INTO t VALUES (" + i + ", 'row-" + i + "')");
            }
        }

        long forcedWrites = H2ForcingFileSystem.forcedWrites() - before;
        assertTrue(forcedWrites > 0,
                "H2 wrote through the forcing scheme and nothing was fsynced, so the filesystem is registered "
                        + "but not reached — the URL rewrite is landing somewhere other than this channel");
    }

    /** The data is still correct: forcing must not change what the database stores, only when it is durable. */
    @Test
    void forcingDoesNotChangeWhatIsStored() throws Exception {
        String forced = provider.enableFor(fileUrl("correct"));

        try (Connection c = DriverManager.getConnection(forced, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (id INT PRIMARY KEY, data VARCHAR)");
            st.execute("INSERT INTO t VALUES (1, 'hello')");
        }
        try (Connection c = DriverManager.getConnection(forced, "sa", "");
             Statement st = c.createStatement();
             var rs = st.executeQuery("SELECT data FROM t WHERE id = 1")) {
            assertTrue(rs.next(), "the row did not survive a clean reopen through the forcing scheme");
            assertEquals("hello", rs.getString(1));
        }
    }
}
