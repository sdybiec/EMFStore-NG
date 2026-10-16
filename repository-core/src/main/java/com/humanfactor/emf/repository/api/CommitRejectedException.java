package com.humanfactor.emf.repository.api;

import com.humanfactor.emf.repository.version.VersionId;

/**
 * Thrown when an optimistic commit cannot proceed (spec §7.1).
 *
 * <h2>Three reasons, and they need different responses</h2>
 * This type carries the server's refusals, and {@link #reason()} says which:
 *
 * <ul>
 *   <li>{@link Reason#STALE_BASE} — the branch head moved since the client's base version. This is the one
 *       EMFStore raises {@code ESUpdateRequiredException} for. The client <b>must update</b> (rebasing its pending
 *       work onto the new head) before retrying; retrying without updating is rejected again for the same
 *       reason, forever.</li>
 *   <li>{@link Reason#LOCKED} — another client holds the project's {@code sync} lock (spec §7.3). The client must
 *       <b>wait</b>. Updating does nothing about someone else's lock, and if the client is already at head the
 *       update is a wasted round trip that returns {@code UP_TO_DATE}.</li>
 *   <li>{@link Reason#METAMODEL_SKEW} — the client declared a metamodel the project is not under. Neither
 *       updating nor waiting helps: <b>this build cannot write to this library</b>, and the remedy is a
 *       different build (or, if the client is the newer one, a metamodel migration of the project).</li>
 * </ul>
 *
 * <p>Until this enum existed the two were distinguishable only by the prose of {@link #getMessage()}, and not even
 * that once they crossed a wire: both transports rebuilt the exception from its message alone, and the SDK layer
 * discarded even that — {@code SynchronizationController} turned any rejection into a bare {@code REJECTED} with no
 * version and no text. So the javadoc's old advice, "the client must update and retry", was the only guidance
 * available and was wrong for half the cases it covered.
 *
 * <p>The ordering matters when reading a rejection: the server checks the lock <em>before</em> the head, so a
 * client whose base is stale <em>and</em> whose project is locked is told {@code LOCKED}. Clearing that condition
 * and retrying can therefore surface a {@code STALE_BASE} it did not previously report — the two are not
 * mutually exclusive, only ordered.
 */
public final class CommitRejectedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Why the server refused, and therefore what the client should do about it. */
    public enum Reason {
        /** The branch head moved since the client's base — update, then retry. */
        STALE_BASE,
        /** Another client holds the sync lock — wait, then retry the commit. Updating will not help. */
        LOCKED,
        /**
         * The committing client declared a metamodel id that is not the project's — retrying is pointless.
         *
         * <p>The vintage check of §14.1's trust boundary: a build generated from one {@code .ecore} committing
         * into a library shared under another. It is not a structural refusal — the package may be perfectly
         * well-formed — and it is not transient, which is why it is a third reason rather than folded into
         * {@code UNKNOWN}. A client that sees this must stop writing, not retry: the operations it would send
         * describe a model the project does not have.
         */
        METAMODEL_SKEW,
        /**
         * The reason did not survive the trip.
         *
         * <p>What an older server sends, since it tags no reason on the wire. A client that must branch on the
         * reason should treat this as {@code STALE_BASE} — the more common case, and the one whose remedy
         * (update and retry) is merely wasteful rather than wrong when applied to a lock.
         */
        UNKNOWN
    }

    private final Reason reason;
    private final VersionId expectedBase;
    private final VersionId actualHead;

    /** A rejection whose reason did not survive the trip — what reconstructing from a message alone can offer. */
    public CommitRejectedException(String message) {
        this(message, Reason.UNKNOWN, null, null);
    }

    public CommitRejectedException(String message, Reason reason, VersionId expectedBase, VersionId actualHead) {
        super(message);
        this.reason = reason == null ? Reason.UNKNOWN : reason;
        this.expectedBase = expectedBase;
        this.actualHead = actualHead;
    }

    /** Why the server refused. {@link Reason#UNKNOWN} when the rejection crossed a wire that did not carry it. */
    public Reason reason() {
        return reason;
    }

    /** Whether the client's project is out of date and must be updated before the commit can land. */
    public boolean isStaleBase() {
        return reason == Reason.STALE_BASE;
    }

    /** Whether another client's sync lock refused this commit, in which case waiting — not updating — is the fix. */
    public boolean isLocked() {
        return reason == Reason.LOCKED;
    }

    /**
     * Whether this client's declared metamodel is not the project's, in which case neither updating nor waiting
     * is the fix — the build itself is wrong for this library.
     */
    public boolean isMetamodelSkew() {
        return reason == Reason.METAMODEL_SKEW;
    }

    /**
     * The base version the client committed against, when known.
     *
     * <p>Present on a {@code STALE_BASE} raised in-process; {@code null} on a {@code LOCKED} rejection, and null
     * over any transport, which carries the reason but not the versions. Read {@link #reason()} rather than
     * inferring from these being null.
     */
    public VersionId expectedBase() {
        return expectedBase;
    }

    /** The head the branch had actually reached, under the same caveats as {@link #expectedBase()}. */
    public VersionId actualHead() {
        return actualHead;
    }

    public static CommitRejectedException staleBase(String projectId, String branch,
                                                    VersionId expected, VersionId actualHead) {
        return new CommitRejectedException("commit rejected on " + projectId + "/" + branch
                + ": base " + expected + " is stale (head is now " + actualHead + ")",
                Reason.STALE_BASE, expected, actualHead);
    }

    public static CommitRejectedException locked(String projectId) {
        return new CommitRejectedException("commit rejected: " + projectId
                + " is locked by another client's sync", Reason.LOCKED, null, null);
    }

    /**
     * The vintage refusal, naming both ids — because the message is the only thing a human reading a log has,
     * and "which one is older" is the first question they will ask.
     */
    public static CommitRejectedException metamodelSkew(String projectId, String declared, String recorded) {
        return new CommitRejectedException("commit rejected on " + projectId
                + ": this client declares metamodel '" + declared + "' but the project is under '" + recorded
                + "'. Retrying will not help -- update the client, or migrate the project's metamodel.",
                Reason.METAMODEL_SKEW, null, null);
    }
}
