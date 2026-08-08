package com.humanfactor.emf.repository.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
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
        // Only DB_USER (optional, has a default) is satisfiable; the required url, port ok, and three secrets are missing.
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
}
