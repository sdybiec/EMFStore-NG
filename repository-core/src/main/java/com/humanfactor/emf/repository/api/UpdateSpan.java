package com.humanfactor.emf.repository.api;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.Serializable;
import java.util.List;
import java.util.Objects;

/**
 * What an update needs, in one answer: the version it reaches and the operations that get it there (spec §7.2).
 *
 * <h2>Why the two travel together</h2>
 * A client applying an incoming span must know which version it landed on — {@code ProjectSpace.setBaseVersion} is
 * the last step of every update — and {@link RepositoryEndpoint#getChanges} returns operations and no version. So a
 * client composing {@code headOf} + {@code getChanges} is not making two calls because it wants two answers; it is
 * making the first call to obtain the argument for the second. Returning the pair removes that dependency and with
 * it the round trip.
 *
 * <p>{@code head} is meaningful even when {@code operations} is empty: that is the up-to-date case, and it still
 * tells the caller what the server's head was at the moment it answered.
 *
 * <h2>Why the digest travels with the span</h2>
 * Drift detection needs the server's digest for the version the client has just landed on, and until this field
 * the client had to go and ask for it. That question is not cheap: {@code stateDigest} returns a stored digest
 * where option B put one and otherwise <b>resolves the whole model and digests it</b>, so an automatic
 * post-update check bought a full server-side materialisation on every update whose head was not a snapshot —
 * which is most of them.
 *
 * <p>Here it is free, and free precisely when it is available: the server has just looked the head version up to
 * build this span, so {@code stateDigest()} on it is a field read. Null means <b>no digest is stored for this
 * version</b> — an ordinary answer under option B, not a failure and not a mismatch — so a client that finds one
 * verifies for nothing, and one that does not gets to <em>choose</em> whether to pay rather than paying by
 * accident.
 *
 * <p>It is populated on the up-to-date answer too, and that is deliberate rather than incidental: an idle client
 * polling an unchanged project never applied a span and so never verified anything, which is exactly the client
 * whose local state has had the longest to rot unobserved.
 *
 * @param head the branch head this span advances the caller to
 * @param operations the operations between the caller's base and {@code head}, oldest first; empty when up to date
 * @param headDigest the digest stored for {@code head}, or null where none is stored — never computed on demand
 * @param headChain the option D history chain at {@code head}, or null where none was recorded. A client folds
 *                  this span's operations onto its own chain and compares; unlike the digest this is not
 *                  sparse — every version written since chains existed has one.
 */
public record UpdateSpan(VersionId head, List<AbstractOperation> operations, String headDigest,
                         String headChain) implements Serializable {

    private static final long serialVersionUID = 1L;

    public UpdateSpan {
        Objects.requireNonNull(head, "head");
        // Copied on the way in, because this crosses a wire and is handed straight to an apply loop: a caller that
        // kept a reference to the list it passed could otherwise mutate a span mid-application.
        operations = List.copyOf(Objects.requireNonNull(operations, "operations"));
    }

    /**
     * A span carrying no digest — for endpoints that compose {@code update} out of {@code headOf} and
     * {@code getChanges} and have no cheap way to know whether one is stored.
     *
     * <p>Null rather than a lookup, because the alternative is an endpoint quietly making the expensive call this
     * field exists to avoid. An endpoint that can answer cheaply should use the three-argument form and say so.
     */
    public UpdateSpan(VersionId head, List<AbstractOperation> operations) {
        this(head, operations, null, null);
    }

    /** Without a chain — for endpoints that know the digest but compose the span and cannot know the chain. */
    public UpdateSpan(VersionId head, List<AbstractOperation> operations, String headDigest) {
        this(head, operations, headDigest, null);
    }

    /** Whether this span can settle a drift check without a further round trip. */
    public boolean hasHeadDigest() {
        return headDigest != null;
    }

    /** Whether this span can settle a history-chain check without a further round trip. */
    public boolean hasHeadChain() {
        return headChain != null;
    }

    /** Whether the caller is already at {@code head} — no operations, nothing to apply. */
    public boolean isUpToDate() {
        return operations.isEmpty();
    }
}
