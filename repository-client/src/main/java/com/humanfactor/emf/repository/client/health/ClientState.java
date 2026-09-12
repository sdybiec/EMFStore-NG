package com.humanfactor.emf.repository.client.health;

/**
 * What a Vellum client can tell its application's user right now — option B of
 * {@code docs/design/client-diagnostics-and-metrics.md} §3.
 *
 * <h2>Why this is an enum and not a number</h2>
 * That note's central point about audiences: a counter is the wrong instrument for "is my work safe?".
 * {@code commitsRejected=3} is a fact a user cannot act on; {@code OFFLINE, 4 edits waiting} is one they can.
 * Six values, deliberately few, because every value an application must render is a value somebody has to design
 * a message for.
 *
 * <h2>The precedence is declared, because a precedence nobody wrote down changes by accident</h2>
 * A client can be several of these at once — offline *and* drifted, draining *and* blocked. When it is, the
 * state reported is the first of these that applies:
 *
 * <ol>
 *   <li>{@link #DRIFTED} — the local model disagrees with the server's. It outranks even being offline, because
 *       it is the only state here that says <em>the work itself may be wrong</em> rather than <em>the work is
 *       waiting</em>. Every other state resolves itself when the network does; this one does not.</li>
 *   <li>{@link #OFFLINE} — no answer from the server. Work is safe locally, which is the ordinary condition of an
 *       offline-first tool and not an error.</li>
 *   <li>{@link #REAUTHENTICATING} — the session expired and is being re-established.</li>
 *   <li>{@link #BLOCKED} — the server is reachable and refusing writes: another client holds the lock.</li>
 *   <li>{@link #DEGRADED} — the server is answering and shedding or draining. Reads work, writes may not.</li>
 *   <li>{@link #ONLINE} — the last exchange succeeded and nothing above applies.</li>
 * </ol>
 */
public enum ClientState {

    /**
     * Nothing has been exchanged with the server yet, so nothing is known.
     *
     * <p>A seventh value in a set the note called "deliberately few", added while building because the
     * alternative was worse: starting at {@link #ONLINE} would claim a successful exchange that never happened.
     * That is the same failure the diagnostics note warns about in its own §5.7 — <em>nobody was looking</em> must
     * stay distinguishable from <em>nothing went wrong</em> — and an initial {@code ONLINE} is precisely that
     * confusion, shipped as a default. It sits outside the precedence list below, because it applies only before
     * anything has happened.
     */
    UNKNOWN,

    /** The last exchange succeeded and nothing is wrong. */
    ONLINE,

    /**
     * The server answered, and answered that it is under pressure — a shed 503 or a draining node. Writes may be
     * refused; a client should back off rather than treat this as an outage, and should not move to another node
     * on a shed, which would redistribute the load it was asked to relieve.
     */
    DEGRADED,

    /** No answer from the server. Pending work is held locally and will be committed when the network returns. */
    OFFLINE,

    /** The session expired and the client is re-establishing it with stored credentials. */
    REAUTHENTICATING,

    /**
     * A drift check found the local model's digest disagreeing with the server's. The work may be wrong rather
     * than merely unsent, which is why this outranks every other state: see the class note.
     */
    DRIFTED,

    /** The server is reachable and refusing writes because another client holds the project's lock. */
    BLOCKED
}
