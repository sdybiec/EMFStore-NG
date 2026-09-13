package com.humanfactor.emf.repository.client.health;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One deduplicated incident: what kind of thing went wrong, where, when it was first and last seen, and how often.
 *
 * <h2>Why this is not a stack trace</h2>
 * A client that retries by design throws routinely and recovers — {@code SyncRetry}, the SSE reconnect loop and the
 * load-shed 503 path all mean a <em>correct</em> client produces exceptions in normal operation. Keeping a trace per
 * throw would fill the record with successful retries and bury the one that mattered. So an incident is a
 * <b>count with a first and a last</b>, which is the shape that makes a storm readable: one record saying
 * ×4,312 beats 4,312 records, and the count is itself the diagnosis.
 *
 * <h2>What may go in facts, and what may not</h2>
 * {@link #facts()} carries structure a support engineer can act on: project and version identifiers, digests,
 * counts, round trips. It carries <b>no model content</b> — not an attribute value, not a canonical form, not a
 * change package. That is not squeamishness: the operator audit record already stores a canonical form's length and
 * digest and never the form, expressly so the audit log does not become a second copy of data that has to be
 * shreddable, and a diagnostic sitting in memory on a laptop has the same obligation with less supervision.
 *
 * <p>The rule bites hardest on drift. {@code DriftReport.differences()} is element-level detail including
 * {@code expected = …} and {@code actual = …} <em>values</em>, so a recorder that folded that list into a record
 * would be copying the model into the diagnostics by accident. {@link IncidentRecorder#recordDrift} records both
 * digests and the <em>number</em> of differences instead, and a test asserts the values never arrive.
 *
 * @param kind        what went wrong — a throwable's simple name, or one of the first-class kinds in
 *                    {@link IncidentRecorder}
 * @param site        where it was captured, named for the operation rather than the line: {@code commit},
 *                    {@code update}, {@code drift-check}
 * @param summary     the <b>first</b> occurrence's message, bounded in length. The first failure is the one FFDC
 *                    exists to keep; later occurrences that differ only in identifiers are counted, not stored
 * @param facts       structured, content-free detail, in insertion order
 * @param firstSeenAt epoch millis of the first occurrence
 * @param lastSeenAt  epoch millis of the most recent occurrence
 * @param occurrences how many times this incident has been recorded
 */
public record IncidentRecord(String kind, String site, String summary, Map<String, String> facts,
                             long firstSeenAt, long lastSeenAt, long occurrences) {

    public IncidentRecord {
        // Not Map.copyOf: that returns an unordered map, and the order these were put in is the order a reader
        // wants them — project, then version, then the digests that differ. An unordered copy would make the
        // rendering of a record vary between runs, which is the one property a bundle in a bug tracker must not
        // have (DiagnosticBundle is byte-reproducible on purpose).
        facts = facts == null ? Map.of()
                : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(facts));
    }

    /** The same incident, seen again at {@code at}: the first summary and time are kept, the count advances. */
    IncidentRecord seenAgain(long at) {
        return new IncidentRecord(kind, site, summary, facts, firstSeenAt, at, occurrences + 1);
    }

    /** Whether this incident has been seen more than once — the difference between a blip and a storm. */
    public boolean isRepeating() {
        return occurrences > 1;
    }

    /**
     * One line for a bundle or a console, naming the count where there is one.
     *
     * <p>The count is printed only when it is above one, because "×1" on every line is noise that hides the ×4,312
     * three rows down.
     */
    @Override
    public String toString() {
        StringBuilder out = new StringBuilder();
        out.append(kind).append(" at ").append(site);
        if (occurrences > 1) {
            out.append(" ×").append(occurrences);
        }
        out.append(": ").append(summary);
        if (!facts.isEmpty()) {
            out.append(" [");
            boolean first = true;
            for (Map.Entry<String, String> fact : facts.entrySet()) {
                if (!first) {
                    out.append(", ");
                }
                out.append(fact.getKey()).append('=').append(fact.getValue());
                first = false;
            }
            out.append(']');
        }
        return out.toString();
    }
}
