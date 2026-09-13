package com.humanfactor.emf.repository.client.health;

/**
 * Where an incident goes when it outlives the process — §4 C of
 * {@code docs/design/client-diagnostics-and-metrics.md}.
 *
 * <h2>Why this is an interface and not a file path</h2>
 * The JVM has a filesystem; the browser has IndexedDB or a download; a headless service may want neither. The
 * shapes are different enough that a sink parameterised by a directory would be a JVM assumption wearing a general
 * name. What they share is this: given an incident, keep it, and stay within a bound.
 *
 * <h2>What a sink is handed, and what it will never be handed</h2>
 * An {@link IncidentRecord}, which carries identifiers, digests and counts and <b>no model content</b> by
 * construction. That is the invariant that lets a sink write to disk at all: the operator audit record already
 * stores a canonical form's length and digest rather than the form, so that the audit log does not become a second
 * copy of data a tenant may need shredded, and a file sitting on a laptop for a week has the same obligation with
 * less supervision.
 *
 * <h2>Retention is the sink's job, not the recorder's</h2>
 * Only the sink knows what its storage costs or how to enumerate it. It must bound by <b>age and size</b> — seven
 * days of a reconnect loop is not a bounded quantity of disk — and it must purge on <b>startup as well as on
 * write</b>, because a desktop client cannot be relied on to be running when a timer would have fired.
 *
 * <h2>A sink must not be able to break what it is recording</h2>
 * Implementations should not throw. {@link IncidentRecorder} swallows anything that escapes anyway, because a
 * diagnostic that turns a diagnosable error into a mystery is worse than no diagnostic, but a sink that quietly
 * fails forever is its own problem — {@link #lastError()} exists so that a bundle can say so.
 */
public interface IncidentSink {

    /** A sink that keeps nothing, for a client with persistence switched off. */
    IncidentSink NONE = new IncidentSink() {
        @Override
        public void write(IncidentRecord record) {
            // deliberately nothing
        }

        @Override
        public void purge() {
            // deliberately nothing
        }

        @Override
        public boolean isPersisting() {
            return false;
        }
    };

    /** Persists one incident. Called when an incident escapes its retry envelope, not on every throw. */
    void write(IncidentRecord record);

    /** Applies retention now. Called on construction and after each write. */
    void purge();

    /** Whether this sink keeps anything — false for {@link #NONE}, so a caller can report that honestly. */
    default boolean isPersisting() {
        return true;
    }

    /**
     * The last failure this sink hit while writing or purging, or null.
     *
     * <p>A sink that cannot write is a diagnostic that is not there, and the difference between *nothing went
     * wrong* and *nothing was recorded* is the whole reason this subsystem exists. Surfacing it is not optional
     * even though failing loudly is.
     */
    default String lastError() {
        return null;
    }
}
