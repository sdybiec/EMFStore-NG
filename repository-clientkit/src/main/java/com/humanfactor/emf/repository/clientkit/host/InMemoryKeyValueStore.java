package com.humanfactor.emf.repository.clientkit.host;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The headless binding of {@link KeyValueStore}: an in-memory map that never fails to persist (there is nothing to
 * persist to). For a non-UI embedder (or a test) that has no durable settings store — the settings simply live for
 * the process lifetime.
 */
public final class InMemoryKeyValueStore implements KeyValueStore {

    private final Map<String, String> values = new ConcurrentHashMap<>();

    @Override
    public String get(String key, String defaultValue) {
        return values.getOrDefault(key, defaultValue);
    }

    @Override
    public void put(String key, String value) {
        values.put(key, value);
    }

    @Override
    public void remove(String key) {
        values.remove(key);
    }

    @Override
    public List<String> keys() {
        return new ArrayList<>(values.keySet());
    }

    @Override
    public void clear() {
        values.clear();
    }

    @Override
    public void flush() {
        // nothing to flush — the store is in memory
    }
}
