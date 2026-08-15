package com.humanfactor.emf.repository.clientkit.merge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An in-memory record of feature-join declarations that misfired at merge time (ADR 0009 Tier A) — a declared join that
 * <em>threw</em> on the two values it was asked to reconcile (e.g. a {@code MAX} declared on a feature that ended up
 * holding incomparable types). The merge itself still resolves safely (the collision falls back to the conflict
 * policy); this log makes the broken declaration <b>discoverable</b> rather than invisibly inert.
 *
 * <p>Aggregated by feature, so a join that misfires on every sync is one entry with an occurrence count, not a flood.
 * Fed from {@link JoinMergePolicy.MisfireListener}; a diagnostics view reads {@link #entries()}. Only value <em>types</em>
 * are retained, never the values themselves, so nothing sensitive leaks into the diagnostic. Thread-safe.
 */
public final class JoinMisfireLog {

    /** One feature's misfire: the value types last seen, the last cause, and how many times it has misfired. */
    public record Entry(String feature, String localType, String incomingType, String cause, int occurrences) {
    }

    private final Map<String, Entry> byFeature = new LinkedHashMap<>();

    /** Records one misfire; the {@code feature}'s entry is created or its occurrence count incremented. */
    public synchronized void record(String feature, Object localValue, Object incomingValue, RuntimeException cause) {
        Entry prior = byFeature.get(feature);
        int occurrences = prior == null ? 1 : prior.occurrences() + 1;
        byFeature.put(feature,
                new Entry(feature, typeName(localValue), typeName(incomingValue), message(cause), occurrences));
    }

    /** A snapshot of the current misfires, in first-seen order. */
    public synchronized List<Entry> entries() {
        return new ArrayList<>(byFeature.values());
    }

    public synchronized boolean isEmpty() {
        return byFeature.isEmpty();
    }

    /** Forgets every recorded misfire (e.g. after the user fixes the declarations). */
    public synchronized void clear() {
        byFeature.clear();
    }

    private static String typeName(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    private static String message(RuntimeException cause) {
        String detail = cause.getMessage();
        return cause.getClass().getSimpleName() + (detail == null ? "" : ": " + detail);
    }
}
