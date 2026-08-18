package com.humanfactor.emf.repository.clientkit.host;

import java.util.List;

/**
 * A namespaced, best-effort string key/value store — the persistence seam the SDK's managers keep small durable
 * settings in (ADR&nbsp;0011). It is deliberately toolkit-free: a manager reads and writes its settings through this
 * seam without naming Eclipse preferences. Writes are best-effort — an in-memory choice always takes effect this
 * session even if it cannot be persisted, so the binding swallows its own backing-store failures rather than throwing
 * (the manager never wraps a call in try/catch). A GUI integrator binds it to its settings store (the RCP workbench
 * binds Eclipse instance-scoped preferences); a headless embedder or test binds {@link InMemoryKeyValueStore}.
 */
public interface KeyValueStore {

    /** The value for {@code key}, or {@code defaultValue} when it is absent (or unreadable). */
    String get(String key, String defaultValue);

    /** Store {@code value} under {@code key} (best-effort persistence). */
    void put(String key, String value);

    /** Remove {@code key} if present (best-effort). */
    void remove(String key);

    /** The keys currently held; an empty list when the store is unreadable. */
    List<String> keys();

    /** Remove every key (best-effort). */
    void clear();

    /** Flush pending writes to durable storage (best-effort; a no-op for a purely in-memory store). */
    void flush();
}
