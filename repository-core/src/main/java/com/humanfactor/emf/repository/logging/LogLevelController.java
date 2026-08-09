package com.humanfactor.emf.repository.logging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Set;

/**
 * Runtime control of the root log level (production-readiness PROD-03) — the classic incident knob: raise
 * verbosity to DEBUG while diagnosing, drop it back to INFO after, without a restart. Wired to the mutable
 * {@code vellum.log.level} config key so it is set through the operator control surface.
 *
 * <p>Vellum compiles against the SLF4J <em>API</em> only; the binding is supplied by the deployment. Because
 * SLF4J's API has no level setter, applying a level is <b>backend-specific</b> — this controller validates and
 * remembers the requested level (so it is always readable), and <b>best-effort</b> pushes it to the backend by
 * reflection when that backend is Logback (the documented binding). Under any other binding, or none (SLF4J is
 * then a no-op), the backend push is a silent no-op; the remembered level still round-trips.
 */
public final class LogLevelController {

    /** The accepted level names (SLF4J's standard set plus OFF). */
    public static final Set<String> LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "OFF");

    private volatile String level;

    /** Starts at {@code initialLevel} (validated) and applies it to the backend best-effort. */
    public LogLevelController(String initialLevel) {
        setLevel(initialLevel);
    }

    /** The current requested root level. */
    public String level() {
        return level;
    }

    /**
     * Validates {@code level} (case-insensitive, one of {@link #LEVELS}), remembers it, and best-effort applies
     * it to a Logback backend by reflection. Throws {@link IllegalArgumentException} on an unknown level.
     */
    public void setLevel(String level) {
        if (level == null) {
            throw new IllegalArgumentException("log level must not be null");
        }
        String normalized = level.trim().toUpperCase(java.util.Locale.ROOT);
        if (!LEVELS.contains(normalized)) {
            throw new IllegalArgumentException("unknown log level '" + level + "' (expected one of " + LEVELS + ")");
        }
        this.level = normalized;
        applyToBackend(normalized);
    }

    /**
     * Pushes the level to the root logger if the SLF4J binding is Logback: {@code rootLogger.setLevel(
     * ch.qos.logback.classic.Level.toLevel(name))}, all by reflection so there is no compile-time dependency on
     * Logback. Any failure (a different binding, no binding) is swallowed — the backend simply keeps its level.
     */
    private static void applyToBackend(String normalized) {
        try {
            Logger root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
            Class<?> logbackLogger = Class.forName("ch.qos.logback.classic.Logger");
            if (!logbackLogger.isInstance(root)) {
                return; // not a Logback backend — nothing to push to
            }
            Class<?> levelClass = Class.forName("ch.qos.logback.classic.Level");
            Object level = levelClass.getMethod("toLevel", String.class).invoke(null, normalized);
            logbackLogger.getMethod("setLevel", levelClass).invoke(root, level);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // No Logback binding (or an incompatible one): the remembered level still round-trips; the backend
            // keeps whatever it had. Log-level control is inherently backend-specific and best-effort here.
        }
    }
}
