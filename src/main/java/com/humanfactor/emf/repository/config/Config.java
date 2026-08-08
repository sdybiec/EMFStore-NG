package com.humanfactor.emf.repository.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The layered configuration facade (production-readiness PROD-06). Composes {@link ConfigSource}s in
 * <b>precedence order</b> (earlier sources win — typically env over file over programmatic defaults), exposes
 * <b>typed accessors</b> that fail fast on malformed values, resolves <b>secrets</b> through a
 * {@link SecretsProvider} kept separate from config files, and offers boot-time {@link #validate(ConfigSchema)}
 * that reports <em>every</em> missing/invalid key at once rather than one restart at a time.
 */
public final class Config {

    private static final Pattern DURATION = Pattern.compile("(\\d+)(ms|s|m|h|d)");
    private static final Pattern SIZE = Pattern.compile("(\\d+)\\s*(b|kb|mb|gb|tb)?", Pattern.CASE_INSENSITIVE);

    private final List<ConfigSource> sources;
    private final SecretsProvider secrets;

    public Config(List<ConfigSource> sources, SecretsProvider secrets) {
        this.sources = List.copyOf(sources);
        this.secrets = secrets;
    }

    /** Layers the given sources (earlier wins) with the environment secrets provider. */
    public static Config of(ConfigSource... sources) {
        return new Config(List.of(sources), SecretsProvider.env());
    }

    /** Returns a copy of this config resolving secrets through {@code secrets}. */
    public Config withSecrets(SecretsProvider secrets) {
        return new Config(sources, secrets);
    }

    // ---- lookup --------------------------------------------------------------

    /** The value for {@code key} from the highest-precedence source that has it. */
    public Optional<String> find(String key) {
        for (ConfigSource source : sources) {
            Optional<String> value = source.get(key);
            if (value.isPresent()) {
                return value;
            }
        }
        return Optional.empty();
    }

    public String require(String key) {
        return find(key).orElseThrow(() -> new ConfigException("missing required config: " + key));
    }

    public String get(String key, String defaultValue) {
        return find(key).orElse(defaultValue);
    }

    public int requireInt(String key) {
        return asInt(key, require(key));
    }

    public int getInt(String key, int defaultValue) {
        return find(key).map(v -> asInt(key, v)).orElse(defaultValue);
    }

    public long getLong(String key, long defaultValue) {
        return find(key).map(v -> asLong(key, v)).orElse(defaultValue);
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        return find(key).map(v -> asBoolean(key, v)).orElse(defaultValue);
    }

    /** A duration like {@code 500ms}, {@code 30s}, {@code 5m}, {@code 2h}, {@code 1d}. */
    public Duration getDuration(String key, Duration defaultValue) {
        return find(key).map(v -> asDuration(key, v)).orElse(defaultValue);
    }

    /** A byte size like {@code 512}, {@code 64KB}, {@code 256MB}, {@code 4GB} (binary units, 1KB = 1024 bytes). */
    public long getBytes(String key, long defaultValue) {
        return find(key).map(v -> asBytes(key, v)).orElse(defaultValue);
    }

    /** Resolves a secret by name through the {@link SecretsProvider} — never from a config source. */
    public char[] secret(String name) {
        return secrets.require(name);
    }

    public SecretsProvider secrets() {
        return secrets;
    }

    // ---- boot validation -----------------------------------------------------

    /**
     * Validates every declared key at once and throws a single {@link ConfigException} listing all problems —
     * so a misconfigured deployment surfaces its full set of errors on the first boot, not one per restart.
     */
    public void validate(ConfigSchema schema) {
        List<String> problems = new ArrayList<>();
        for (ConfigKey k : schema.keys()) {
            if (k.secret()) {
                if (k.required() && secrets.find(k.key()).isEmpty()) {
                    problems.add("missing required secret: " + k.key()
                            + " (provide via " + SecretsProvider.envVar(k.key()) + " or the secrets backend)");
                }
                continue;
            }
            if (k.required() && k.defaultValue() == null && find(k.key()).isEmpty()) {
                problems.add("missing required config: " + k.key()
                        + " (set via " + ConfigSource.toEnv(k.key()) + " or the config file)");
            } else {
                find(k.key()).ifPresent(v -> validateType(k, v, problems));
            }
        }
        if (!problems.isEmpty()) {
            throw new ConfigException("invalid configuration (" + problems.size() + " problem"
                    + (problems.size() == 1 ? "" : "s") + "):\n  - " + String.join("\n  - ", problems));
        }
    }

    /** Best-effort format check driven by the key name suffix — catches typos in numeric/duration values. */
    private void validateType(ConfigKey k, String value, List<String> problems) {
        try {
            checkValue(k.key(), value);
        } catch (ConfigException e) {
            problems.add(e.getMessage());
        }
    }

    /**
     * Type-checks a single {@code (key, value)} by the key's naming convention, throwing {@link ConfigException}
     * on a malformed value. Shared by boot validation and by {@code MutableConfig} so a runtime retune is
     * validated the same way boot is.
     */
    public static void checkValue(String key, String value) {
        if (key.endsWith(".port") || key.endsWith(".interval") || key.endsWith(".sample-rate")
                || key.endsWith(".threads") || key.endsWith(".size") || key.endsWith(".max")
                || key.endsWith("-concurrent")) {
            asInt(key, value);
        } else if (key.endsWith("-commits") || key.endsWith("-operations")) {
            asLong(key, value);
        } else if (key.endsWith(".timeout") || key.endsWith(".ttl") || key.endsWith(".window")) {
            asDuration(key, value);
        } else if (key.endsWith(".budget")) {
            asBytes(key, value);
        } else if (key.endsWith(".enabled")) {
            asBoolean(key, value);
        } else if (key.endsWith(".level")) {
            asLogLevel(key, value);
        }
    }

    private static final java.util.Set<String> LOG_LEVELS =
            java.util.Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "OFF");

    private static void asLogLevel(String key, String v) {
        if (!LOG_LEVELS.contains(v.trim().toUpperCase(java.util.Locale.ROOT))) {
            throw new ConfigException("config " + key + " must be one of " + LOG_LEVELS + ", got '" + v + "'");
        }
    }

    // ---- parsing (fail fast with the key named) ------------------------------

    private static int asInt(String key, String v) {
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new ConfigException("config " + key + " must be an integer, got '" + v + "'");
        }
    }

    private static long asLong(String key, String v) {
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new ConfigException("config " + key + " must be a long, got '" + v + "'");
        }
    }

    private static boolean asBoolean(String key, String v) {
        String t = v.trim().toLowerCase();
        if (t.equals("true")) {
            return true;
        }
        if (t.equals("false")) {
            return false;
        }
        throw new ConfigException("config " + key + " must be true or false, got '" + v + "'");
    }

    private static long asBytes(String key, String v) {
        Matcher m = SIZE.matcher(v.trim());
        if (!m.matches()) {
            throw new ConfigException("config " + key + " must be a byte size like 256MB/4GB, got '" + v + "'");
        }
        long n = Long.parseLong(m.group(1));
        String unit = m.group(2) == null ? "b" : m.group(2).toLowerCase();
        return switch (unit) {
            case "b" -> n;
            case "kb" -> n * 1024L;
            case "mb" -> n * 1024L * 1024L;
            case "gb" -> n * 1024L * 1024L * 1024L;
            default -> n * 1024L * 1024L * 1024L * 1024L;
        };
    }

    private static Duration asDuration(String key, String v) {
        Matcher m = DURATION.matcher(v.trim());
        if (!m.matches()) {
            throw new ConfigException("config " + key + " must be a duration like 30s/5m/2h, got '" + v + "'");
        }
        long n = Long.parseLong(m.group(1));
        return switch (m.group(2)) {
            case "ms" -> Duration.ofMillis(n);
            case "s" -> Duration.ofSeconds(n);
            case "m" -> Duration.ofMinutes(n);
            case "h" -> Duration.ofHours(n);
            default -> Duration.ofDays(n);
        };
    }
}
