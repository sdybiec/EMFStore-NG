package com.humanfactor.emf.repository.client.progress;

/**
 * The places a long client operation may be stopped — the closed set, declared here rather than decided at a call
 * site.
 *
 * <h2>Why an enum and not a string</h2>
 * {@code client-progress-and-cancellation.md} §4 chooses <em>cancel at declared safe points only</em>, and the
 * word that carries the design is <b>declared</b>. A {@code String} argument would let any call site announce
 * itself a safe point, which is how a closed set becomes an open one without a review: the next person who wants
 * a responsive button adds {@code stopIfRequested("mid-apply")} and the model tears. Adding a constant here is a
 * diff to this file, which is where someone will ask whether stopping there is actually free.
 *
 * <p>The set is kept honest from both ends by {@code SafePointsAreDeclaredTest}: a constant with no call site
 * fails, and so does a call site that consults cancellation any other way. A declared safe point nothing reaches
 * is a comment with an enum around it.
 *
 * <h2>What is not here, and why each one is not</h2>
 * <ul>
 *   <li><b>Mid-span apply</b> — {@code SynchronizationController.applyRaw} walks a span of operations into the
 *       project model. Stopping between two of them leaves a workspace holding half a version: a state no server
 *       ever produced and nothing can name. The span has to land whole or not at all, which is why the split in
 *       §6d put the <em>fetch</em> on a worker and left the apply where mutation is serialized.</li>
 *   <li><b>The dispatched request</b> — once {@code server.commit} is on the wire, this is exactly the ack-lost
 *       case the idempotent commit token and the pending log's base stamp exist to survive. A client that
 *       "cancels" there undoes nothing; it chooses to stop listening, and the next sync discovers what actually
 *       happened. Offering a button for that is offering to lie.</li>
 * </ul>
 *
 * <h2>Every constant states its consequence</h2>
 * Not decoration. §4's rule is that <em>a cancel that sometimes silently means neither "stopped" nor "undone" is
 * worse than no cancel at all, because the user will believe it</em> — so the thing the user is told is part of
 * the safe point, written next to the reason it is safe, and travels in the {@link OperationAbandoned} message
 * rather than being re-invented by each frontend.
 */
public enum SafePoint {

    /**
     * Between two attachment uploads.
     *
     * <p>Free because blobs are content-addressed and the server deduplicates: an uploaded blob stays uploaded
     * and costs nothing the second time, and a blob not yet uploaded is still referenced by the pending change
     * set, so the next commit uploads it.
     *
     * <p><b>The whole operation stops, not just the upload.</b> Abandoning here <em>throws</em>, so a commit that
     * follows the upload is never reached. That is load-bearing: a commit whose blobs were only half uploaded
     * would reference bytes the server does not have, which is a dangling reference the hash-match guard cannot
     * see because the upload it would have checked never ran.
     */
    BETWEEN_ATTACHMENT_UPLOADS(
            "before uploading the remaining attachments",
            "the attachments already uploaded stay on the server, the rest stay pending, and nothing was committed"),

    /**
     * Between two attempts of a retry loop, which is where a contended client spends its time.
     *
     * <p>Free because a refused commit or a refused lock changed nothing: the attempt that was refused sent
     * nothing that landed, and the local work is still pending. This is the same promise {@code syncWhenFree}
     * already makes when its deadline expires — the user is choosing to stop waiting sooner.
     *
     * <p><b>It throws rather than ending the loop quietly</b>, and that is the point. Both retry loops treat a
     * {@code pause} that returns false as a reason to fall out and report {@code SyncNotConvergedException} —
     * after calling {@code recordRetriesExhausted}. Routing a deliberate stop down that path would tell the user
     * their sync did not converge and count a retry exhaustion in {@code ClientMetrics} that never happened: a
     * misreport in the give-up message and in the instrument at once.
     */
    BETWEEN_RETRY_ATTEMPTS(
            "while waiting to retry",
            "nothing was sent on this attempt and your local work is untouched — the next sync carries it");

    private final String where;
    private final String consequence;

    SafePoint(String where, String consequence) {
        this.where = where;
        this.consequence = consequence;
    }

    /** Where the work stopped, in the user's words — "while waiting to retry". */
    public String where() {
        return where;
    }

    /** What is true now that it has stopped. The half the user has to believe, so it is written once. */
    public String consequence() {
        return consequence;
    }

    /** The sentence a frontend shows: <em>Stopped while waiting to retry — nothing was sent…</em> */
    public String describe() {
        return "Stopped " + where + " — " + consequence + ".";
    }
}
