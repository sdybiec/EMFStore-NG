package com.humanfactor.emf.repository.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * A runtime-override layer over a boot {@link Config} (production-readiness PROD-06 follow-up). Boot loads the
 * layered, validated config once; this overlay then holds in-memory <b>overrides</b> for the keys a
 * {@link ConfigSchema} marks {@link ConfigKey#mutable() mutable}, so an operator can retune them live through
 * the control surface without a restart — the mechanism generalizing the snapshot cache's {@code resize()} and
 * the per-project snapshot-interval override to any mutable key.
 *
 * <p>Reads return the override when present, else fall through to the boot config (else the caller's default).
 * {@link #set} is the guarded write: it rejects an unknown key, rejects a non-mutable key (a boot-only setting
 * cannot be changed at runtime), validates the value the same way boot does ({@link Config#checkValue}), then
 * applies it and notifies {@link #onChange listeners} so the owning subsystem reconfigures itself. The
 * control-surface layer ({@code AdminControlApi}) adds authentication, the operator-role gate, and the audit
 * record around these calls.
 */
public final class MutableConfig {

    private final Config base;
    private final Map<String, ConfigKey> keys = new LinkedHashMap<>();
    private final Map<String, String> overrides = new ConcurrentHashMap<>();
    private final List<BiConsumer<String, String>> listeners = new CopyOnWriteArrayList<>();

    public MutableConfig(Config base, ConfigSchema schema) {
        this.base = base;
        for (ConfigKey k : schema.keys()) {
            keys.put(k.key(), k);
        }
    }

    // ---- reads (override first, then the boot config) -------------------------

    public Optional<String> find(String key) {
        String o = overrides.get(key);
        return o != null ? Optional.of(o) : base.find(key);
    }

    public String get(String key, String defaultValue) {
        return find(key).orElse(defaultValue);
    }

    public int getInt(String key, int defaultValue) {
        String o = overrides.get(key);
        return o != null ? Integer.parseInt(o.trim()) : base.getInt(key, defaultValue);
    }

    public long getLong(String key, long defaultValue) {
        String o = overrides.get(key);
        return o != null ? Long.parseLong(o.trim()) : base.getLong(key, defaultValue);
    }

    public long getBytes(String key, long defaultValue) {
        String o = overrides.get(key);
        return o != null ? Config.of(ConfigSource.map(Map.of(key, o))).getBytes(key, defaultValue)
                : base.getBytes(key, defaultValue);
    }

    public Duration getDuration(String key, Duration defaultValue) {
        String o = overrides.get(key);
        return o != null ? Config.of(ConfigSource.map(Map.of(key, o))).getDuration(key, defaultValue)
                : base.getDuration(key, defaultValue);
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        String o = overrides.get(key);
        return o != null ? Boolean.parseBoolean(o.trim()) : base.getBoolean(key, defaultValue);
    }

    // ---- guarded runtime write ------------------------------------------------

    /**
     * Retunes a mutable key at runtime and notifies listeners. Throws {@link ConfigException} if the key is
     * unknown, not mutable, or the value is malformed for the key's type (validated as boot would).
     */
    public void set(String key, String value) {
        ConfigKey k = keys.get(key);
        if (k == null) {
            throw new ConfigException("unknown config key: " + key);
        }
        if (!k.mutable()) {
            throw new ConfigException("config key is not mutable at runtime: " + key
                    + " (a boot-only setting — change it in config and restart)");
        }
        Config.checkValue(key, value); // same type validation as boot
        overrides.put(key, value);
        notifyListeners(key, value);
    }

    /** Clears a runtime override, reverting the key to its boot value, and notifies listeners of the reverted value. */
    public void reset(String key) {
        ConfigKey k = keys.get(key);
        if (k == null) {
            throw new ConfigException("unknown config key: " + key);
        }
        overrides.remove(key);
        notifyListeners(key, base.find(key).orElse(k.defaultValue()));
    }

    /** True if {@code key} currently carries a runtime override. */
    public boolean isOverridden(String key) {
        return overrides.containsKey(key);
    }

    /**
     * Registers a listener invoked on every {@link #set}/{@link #reset} with the changed key and its new
     * effective value ({@code null} when a reset leaves the key unset). A subsystem registers here to
     * reconfigure itself — e.g. a rate limiter re-reads its limit and window.
     */
    public void onChange(BiConsumer<String, String> listener) {
        listeners.add(listener);
    }

    // ---- control-surface view -------------------------------------------------

    /** The current effective value of every mutable key (override or boot value), for the operator read. */
    public List<Entry> mutableEntries() {
        List<Entry> out = new ArrayList<>();
        for (ConfigKey k : keys.values()) {
            if (k.mutable()) {
                out.add(new Entry(k.key(), find(k.key()).orElse(k.defaultValue()),
                        k.defaultValue(), overrides.containsKey(k.key()), k.description()));
            }
        }
        return out;
    }

    /** A mutable key's effective value, its default, whether it is currently overridden, and its description. */
    public record Entry(String key, String value, String defaultValue, boolean overridden, String description) {
    }

    private void notifyListeners(String key, String value) {
        for (BiConsumer<String, String> listener : listeners) {
            listener.accept(key, value);
        }
    }
}
