package com.humanfactor.emf.repository.config;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The layered configuration facade (PROD-06): precedence across sources, typed fail-fast accessors, secrets
 * kept out of config sources, and boot validation that reports every problem at once.
 */
@Tag("docs")
class ConfigTest {

    @Test
    void environmentOverridesTheFileDefault() {
        Properties file = new Properties();
        file.setProperty("vellum.http.port", "8443");
        file.setProperty("vellum.db.user", "fromfile");
        Config config = Config.of(
                ConfigSource.env(Map.of("VELLUM_HTTP_PORT", "9000")), // env wins where present
                ConfigSource.properties(file));

        assertEquals(9000, config.getInt("vellum.http.port", 0)); // env override
        assertEquals("fromfile", config.require("vellum.db.user")); // falls through to the file
    }

    @Test
    void typedAccessorsParseAndFailFast() {
        Config config = Config.of(ConfigSource.map(Map.of(
                "n", "42", "flag", "true", "t", "5m", "bad", "notanumber")));

        assertEquals(42, config.getInt("n", 0));
        assertTrue(config.getBoolean("flag", false));
        assertEquals(Duration.ofMinutes(5), config.getDuration("t", Duration.ZERO));
        assertEquals(7, config.getInt("missing", 7)); // default when absent

        ConfigException bad = assertThrows(ConfigException.class, () -> config.getInt("bad", 0));
        assertTrue(bad.getMessage().contains("bad")); // the key is named in the error
    }

    @Test
    void byteSizesParseWithBinaryUnits() {
        Config config = Config.of(ConfigSource.map(Map.of(
                "raw", "512", "kb", "64KB", "mb", "256MB", "gb", "4gb", "junk", "big")));

        assertEquals(512L, config.getBytes("raw", 0));
        assertEquals(64L * 1024, config.getBytes("kb", 0));
        assertEquals(256L * 1024 * 1024, config.getBytes("mb", 0));
        assertEquals(4L * 1024 * 1024 * 1024, config.getBytes("gb", 0)); // case-insensitive unit
        assertEquals(7L, config.getBytes("missing", 7)); // default when absent

        ConfigException bad = assertThrows(ConfigException.class, () -> config.getBytes("junk", 0));
        assertTrue(bad.getMessage().contains("junk"));
    }

    @Test
    void validateCatchesAMalformedByteBudget() {
        Config config = Config.of(ConfigSource.map(Map.of(
                        "vellum.db.url", "jdbc:h2:mem:x",
                        "vellum.cache.budget", "enormous")))
                .withSecrets(SecretsProvider.map(Map.of(
                        "vellum.db.password", "p".toCharArray(),
                        "vellum.tls.keystore.password", "p".toCharArray(),
                        "vellum.keyring.master", "p".toCharArray())));

        ConfigException e = assertThrows(ConfigException.class, () -> config.validate(VellumConfigKeys.SCHEMA));
        assertTrue(e.getMessage().contains("vellum.cache.budget"), e.getMessage());
    }

    @Test
    void requireThrowsWhenAbsent() {
        Config config = Config.of(ConfigSource.map(Map.of()));
        ConfigException e = assertThrows(ConfigException.class, () -> config.require("vellum.db.url"));
        assertTrue(e.getMessage().contains("vellum.db.url"));
    }

    @Test
    void secretsComeFromTheSecretsProviderNotConfigSources() {
        // The password is present as a config value, but secret() must NOT read it from a source.
        Config config = Config.of(ConfigSource.map(Map.of("vellum.db.password", "leaked-in-file")))
                .withSecrets(SecretsProvider.map(Map.of("vellum.db.password", "real".toCharArray())));

        assertArrayEquals("real".toCharArray(), config.secret("vellum.db.password"));
        // require() returns a fresh copy each call (so a caller can wipe it).
        char[] first = config.secret("vellum.db.password");
        first[0] = 'X';
        assertArrayEquals("real".toCharArray(), config.secret("vellum.db.password"));
    }

    @Test
    void validateReportsEveryMissingKeyAtOnce() {
        // Nothing required is present: the url and three secrets are all missing. The optional keys are
        // satisfiable by being absent, whether or not they declare a default — validate() only reports a key
        // that is required and has none.
        Config config = Config.of(ConfigSource.map(Map.of())).withSecrets(SecretsProvider.none());

        ConfigException e = assertThrows(ConfigException.class,
                () -> config.validate(VellumConfigKeys.SCHEMA));
        String msg = e.getMessage();
        assertTrue(msg.contains("vellum.db.url"), msg);              // required config
        assertTrue(msg.contains("vellum.db.password"), msg);         // required secret
        assertTrue(msg.contains("vellum.keyring.master"), msg);      // required secret
        assertTrue(msg.contains("VELLUM_SECRET_DB_PASSWORD"), msg);  // tells the operator how to provide it
    }

    @Test
    void validatePassesWhenEverythingRequiredIsPresent() {
        Config config = Config.of(ConfigSource.map(Map.of("vellum.db.url", "jdbc:h2:mem:x")))
                .withSecrets(SecretsProvider.map(Map.of(
                        "vellum.db.password", "p".toCharArray(),
                        "vellum.tls.keystore.password", "p".toCharArray(),
                        "vellum.keyring.master", "p".toCharArray())));
        config.validate(VellumConfigKeys.SCHEMA); // no throw
    }

    @Test
    void validateCatchesAMalformedNumericValue() {
        Config config = Config.of(ConfigSource.map(Map.of(
                        "vellum.db.url", "jdbc:h2:mem:x",
                        "vellum.repository.port", "not-a-port")))
                .withSecrets(SecretsProvider.map(Map.of(
                        "vellum.db.password", "p".toCharArray(),
                        "vellum.tls.keystore.password", "p".toCharArray(),
                        "vellum.keyring.master", "p".toCharArray())));

        ConfigException e = assertThrows(ConfigException.class, () -> config.validate(VellumConfigKeys.SCHEMA));
        assertTrue(e.getMessage().contains("vellum.repository.port"));
    }

    @Test
    void theSchemaRendersEveryKeyIntoTheReference() {
        String md = VellumConfigKeys.SCHEMA.toMarkdown();
        for (ConfigKey k : VellumConfigKeys.SCHEMA.keys()) {
            assertTrue(md.contains(k.key()), "config reference is missing " + k.key());
        }
        assertTrue(md.contains("Secret")); // the reference flags which keys are secrets
    }

    /**
     * The committed reference must carry the *current* generated table verbatim, so the docs cannot silently drift
     * from the schema (which is exactly what happened when several browser/presence keys were added to the schema but
     * the reference was never regenerated). The doc wraps the generated `toMarkdown()` block in hand-written prose, so
     * we assert containment of the exact block rather than whole-file equality. Skips (rather than fails) only when the
     * doc isn't reachable from the module — e.g. an unusual build layout — so the normal reactor build still enforces it.
     *
     * <p>Line endings are normalised before the comparison, and the claim is the reason: what must not drift is the
     * table's <em>content</em>, and a newline convention is not content. {@code toMarkdown()} builds the block with
     * {@code '\n'}, so on a checkout that rewrote the doc to CRLF — Git for Windows does exactly that by default —
     * the raw {@code contains} fails at the first line break and reports drift that has not happened. The repository
     * pins LF in {@code .gitattributes}, which is the real fix; this keeps the assertion about the thing it is about
     * even on a working copy that was made some other way.
     */
    @Test
    void theCommittedReferenceMatchesTheGeneratedTable() throws IOException {
        Path doc = configReference();
        assertTrue(Files.exists(doc),
                "docs/config-reference.md was not found (looked from " + System.getProperty("user.dir") + "). This "
                        + "used to skip here, on the grounds that an unusual build layout should not fail the "
                        + "build — which meant a missing, moved or renamed doc turned the drift pin off silently "
                        + "and left a green build behind it. A pin that cannot find what it pins is not a passing "
                        + "pin, so it fails and says where it looked");
        String committed = Files.readString(doc, StandardCharsets.UTF_8).replace("\r\n", "\n");
        String generated = VellumConfigKeys.SCHEMA.toMarkdown();
        assertTrue(committed.contains(generated),
                "docs/config-reference.md has drifted from the schema — regenerate its key table from "
                        + "VellumConfigKeys.SCHEMA.toMarkdown()");
    }

    /**
     * The reference doc, found by walking up to the repository root rather than counting {@code ".."} from one
     * module.
     *
     * <p>The fixed relative path was the reason the skip existed: it is correct only while this module sits exactly
     * one level below the root, so any other layout made the doc "not reachable" and the pin quietly stood down.
     * Walking up removes the fragility the skip was compensating for, which is what lets the check above fail
     * honestly when the doc is genuinely gone.
     */
    private static Path configReference() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs").resolve("config-reference.md"))) {
            dir = dir.getParent();
        }
        return dir == null
                ? Path.of(System.getProperty("user.dir"), "..", "docs", "config-reference.md").normalize()
                : dir.resolve("docs").resolve("config-reference.md");
    }
}
