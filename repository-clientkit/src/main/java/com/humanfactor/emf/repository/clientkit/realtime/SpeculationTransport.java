package com.humanfactor.emf.repository.clientkit.realtime;

/**
 * The seam that carries {@linkplain SpeculationFrame speculation} to and from the server (offline-client spec §10.6) —
 * the speculative-shadow counterpart of {@link PresenceTransport}. It keeps {@link SpeculationRegistry} and any UI
 * independent of how uncommitted operations travel: the production binding is a WebSocket to
 * {@code /speculation/{projectId}}; tests and headless callers use an in-memory double.
 *
 * <p>Opening a channel begins delivery of the project's peers' speculation to the {@link Sink}. A caller normally
 * passes the three {@link SpeculationRegistry} methods straight through, which is why the sink has exactly those three
 * shapes and no more.
 */
public interface SpeculationTransport {

    /**
     * What a transport delivers upward. Three events, and the third is the one that is easy to leave out.
     *
     * <p>Frames may arrive on any thread; the RCP marshals onto the UI thread.
     */
    interface Sink {

        /** {@code origin}'s next speculative operations arrived, under stream number {@code seq}. */
        void speculated(String origin, long seq, java.util.List<com.humanfactor.emf.repository.operation.AbstractOperation> ops);

        /** {@code origin}'s edit ended — it abandoned, its socket closed, or the server refused one of its frames. */
        void abandoned(String origin);

        /**
         * The connection was re-established, so every preview from before it must be dropped.
         *
         * <p>Not an optimisation. While the socket was down this client received nothing — including the
         * {@code abandoned} frames for peers that finished or crashed in the meantime. Keeping the old previews would
         * show edits that are over, and resuming a numbered stream across the gap would show a preview built from two
         * halves of different edits. Both are plausible, wrong pictures; a reconnect therefore starts from clean.
         */
        void reset();
    }

    /**
     * Open a speculation channel for {@code projectId}, delivering peers' speculation to {@code sink}. The
     * authenticated user's identity is supplied by the transport binding (from the session), never by the caller, so
     * a client cannot attribute an edit to someone else.
     */
    SpeculationChannel open(String projectId, Sink sink);
}
