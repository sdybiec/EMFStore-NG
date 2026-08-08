package com.humanfactor.emf.repository.config;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The runtime-override layer: reads fall through to boot, set is gated to mutable keys + validated, listeners fire. */
class MutableConfigTest {

    private MutableConfig runtime(Map<String, String> boot) {
        return new MutableConfig(Config.of(ConfigSource.map(boot)), VellumConfigKeys.SCHEMA);
    }

    @Test
    void readsFallThroughToBootThenOverride() {
        MutableConfig cfg = runtime(Map.of(VellumConfigKeys.RATE_LIMIT_MAX, "100"));
        assertEquals(100, cfg.getInt(VellumConfigKeys.RATE_LIMIT_MAX, 0)); // boot value

        cfg.set(VellumConfigKeys.RATE_LIMIT_MAX, "250");
        assertEquals(250, cfg.getInt(VellumConfigKeys.RATE_LIMIT_MAX, 0)); // override wins
        assertTrue(cfg.isOverridden(VellumConfigKeys.RATE_LIMIT_MAX));

        cfg.reset(VellumConfigKeys.RATE_LIMIT_MAX);
        assertEquals(100, cfg.getInt(VellumConfigKeys.RATE_LIMIT_MAX, 0)); // back to boot
        assertFalse(cfg.isOverridden(VellumConfigKeys.RATE_LIMIT_MAX));
    }

    @Test
    void setRejectsANonMutableKey() {
        MutableConfig cfg = runtime(Map.of());
        // repository.port is a boot-only (optional, not mutable) key.
        ConfigException e = assertThrows(ConfigException.class,
                () -> cfg.set(VellumConfigKeys.REPOSITORY_PORT, "9000"));
        assertTrue(e.getMessage().contains("not mutable"), e.getMessage());
    }

    @Test
    void setRejectsAnUnknownKey() {
        MutableConfig cfg = runtime(Map.of());
        ConfigException e = assertThrows(ConfigException.class, () -> cfg.set("vellum.nope", "x"));
        assertTrue(e.getMessage().contains("unknown config key"), e.getMessage());
    }

    @Test
    void setValidatesTheValueTypeLikeBoot() {
        MutableConfig cfg = runtime(Map.of());
        ConfigException e = assertThrows(ConfigException.class,
                () -> cfg.set(VellumConfigKeys.RATE_LIMIT_MAX, "not-an-int"));
        assertTrue(e.getMessage().contains(VellumConfigKeys.RATE_LIMIT_MAX), e.getMessage());
    }

    @Test
    void listenersFireOnSetAndReset() {
        MutableConfig cfg = runtime(Map.of(VellumConfigKeys.ADMISSION_MAX_CONCURRENT, "64"));
        List<String> events = new ArrayList<>();
        cfg.onChange((k, v) -> events.add(k + "=" + v));

        cfg.set(VellumConfigKeys.ADMISSION_MAX_CONCURRENT, "32");
        cfg.reset(VellumConfigKeys.ADMISSION_MAX_CONCURRENT);

        assertEquals(List.of(
                VellumConfigKeys.ADMISSION_MAX_CONCURRENT + "=32",
                VellumConfigKeys.ADMISSION_MAX_CONCURRENT + "=64"), events); // set → new value, reset → boot value
    }

    @Test
    void logLevelIsMutableAndTypeValidated() {
        MutableConfig cfg = runtime(Map.of(VellumConfigKeys.LOG_LEVEL, "INFO"));
        cfg.set(VellumConfigKeys.LOG_LEVEL, "debug"); // accepted, normalized by the backend controller
        assertEquals("debug", cfg.get(VellumConfigKeys.LOG_LEVEL, "INFO")); // stored verbatim; the controller normalizes
        assertThrows(ConfigException.class, () -> cfg.set(VellumConfigKeys.LOG_LEVEL, "LOUD"));
    }

    @Test
    void mutableEntriesListsOnlyMutableKeysWithEffectiveValues() {
        MutableConfig cfg = runtime(Map.of(VellumConfigKeys.RATE_LIMIT_MAX, "100"));
        cfg.set(VellumConfigKeys.RATE_LIMIT_MAX, "300");

        List<MutableConfig.Entry> entries = cfg.mutableEntries();
        assertTrue(entries.stream().allMatch(e -> VellumConfigKeys.SCHEMA.keys().stream()
                .anyMatch(k -> k.key().equals(e.key()) && k.mutable())), "only mutable keys are listed");
        MutableConfig.Entry rl = entries.stream()
                .filter(e -> e.key().equals(VellumConfigKeys.RATE_LIMIT_MAX)).findFirst().orElseThrow();
        assertEquals("300", rl.value());
        assertTrue(rl.overridden());
        // A non-mutable key never appears.
        assertFalse(entries.stream().anyMatch(e -> e.key().equals(VellumConfigKeys.REPOSITORY_PORT)));
    }
}
