package com.humanfactor.emf.repository.config;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Function;

/**
 * One source of configuration values (production-readiness PROD-06). Sources are layered in a {@link Config}
 * with defined precedence, so an operator can override a file default with an environment variable without
 * editing the file. Non-secret values only — credentials come from a {@link SecretsProvider}, never a config
 * source.
 */
public interface ConfigSource {

    /** The raw string value for {@code key} (a dotted lowercase name, e.g. {@code vellum.db.url}), if present. */
    Optional<String> get(String key);

    /** A short label used in diagnostics ("env", "file", …). */
    default String name() {
        return "source";
    }

    /** Reads from process environment variables, mapping {@code vellum.db.url} → {@code VELLUM_DB_URL}. */
    static ConfigSource env() {
        return env(System.getenv());
    }

    /** As {@link #env()}, over an explicit environment map (for tests). */
    static ConfigSource env(Map<String, String> env) {
        return named("env", key -> env.get(toEnv(key)));
    }

    /** Reads from a {@link Properties} object (e.g. a loaded {@code vellum.properties}). */
    static ConfigSource properties(Properties properties) {
        return named("file", properties::getProperty);
    }

    /** Reads from a plain map (for tests / programmatic defaults). */
    static ConfigSource map(Map<String, String> values) {
        return named("map", values::get);
    }

    /** {@code vellum.db.url} → {@code VELLUM_DB_URL}: uppercase, dots and dashes to underscores. */
    static String toEnv(String key) {
        return key.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
    }

    private static ConfigSource named(String name, Function<String, String> lookup) {
        return new ConfigSource() {
            @Override
            public Optional<String> get(String key) {
                return Optional.ofNullable(lookup.apply(key));
            }

            @Override
            public String name() {
                return name;
            }
        };
    }
}
