package com.humanfactor.emf.repository.api;

import com.humanfactor.emf.repository.version.VersionId;

import java.util.Objects;

/**
 * One partition, checked out at a version — step 3 of {@code docs/design/partition-scoped-reads.md}.
 *
 * <h2>Deliberately not a {@link CheckoutResult}</h2>
 *
 * The same decision as {@link PartitionRead} not being a {@code Project}, one layer up and with more at stake,
 * because a {@code CheckoutResult} is <b>exactly</b> what a client hands to a commit as its base. A fragment in
 * that position states that every element outside the partition was deleted: a clean commit, a valid blob, and a
 * silently destroyed project.
 *
 * <p>So the two results do not share a type and nothing converts between them. A caller that has one and wants
 * the other has to perform a whole-project checkout, which is a different call to a different route — visible in
 * the code rather than implied by an assignment.
 *
 * <p><b>And until step 4 lands this is not navigable.</b> References crossing out of the partition point at
 * elements it does not contain; the design note says in as many words that "a client that asks for one partition
 * gets a model it cannot navigate out of". That is a property of this type today, not a caveat about the future.
 *
 * @param partition the members and the declaration they were partitioned under
 * @param version   the version checked out — the branch head at the time of the call
 * @param branch    the branch whose head was read, or {@code null} for a checkout addressed by version —
 *                  {@link CheckoutResult} uses the same convention, and a proxy resolve is addressed by version
 *                  precisely so it cannot drift to a head that has moved
 */
public record PartitionCheckout(PartitionRead partition, VersionId version, String branch) {

    public PartitionCheckout {
        Objects.requireNonNull(partition, "partition");
        Objects.requireNonNull(version, "version");
        // branch may be null: a version-addressed checkout has no branch, as CheckoutResult has always had it.
        // Requiring one here was wrong and only end-to-end wiring showed it -- a proxy resolves AT A VERSION,
        // so the fetch behind it cannot be branch-addressed without reintroducing the torn read the pinned
        // version exists to prevent.
    }
}
