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
 * @param head the branch head this span advances the caller to
 * @param operations the operations between the caller's base and {@code head}, oldest first; empty when up to date
 */
public record UpdateSpan(VersionId head, List<AbstractOperation> operations) implements Serializable {

    private static final long serialVersionUID = 1L;

    public UpdateSpan {
        Objects.requireNonNull(head, "head");
        // Copied on the way in, because this crosses a wire and is handed straight to an apply loop: a caller that
        // kept a reference to the list it passed could otherwise mutate a span mid-application.
        operations = List.copyOf(Objects.requireNonNull(operations, "operations"));
    }

    /** Whether the caller is already at {@code head} — no operations, nothing to apply. */
    public boolean isUpToDate() {
        return operations.isEmpty();
    }
}
