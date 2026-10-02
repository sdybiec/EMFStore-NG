package com.humanfactor.emf.repository.version;

import java.util.Objects;

/**
 * A version's identity and lineage, without its contents (D-207).
 *
 * <p>Everything in a {@link Version} except the two fields that can be arbitrarily large: the change package
 * and the snapshot. A snapshot carries the <em>whole project</em>, so a {@code Version} obtained for its branch
 * name or its history chain costs as much memory as the library it describes — which is what exhausted a heap
 * twice, and {@code PersistenceProvider.branchOf} is the narrower fix that came out of the first time (D-230).
 *
 * <p>This is that fix generalised, because the commit path needs three of these fields rather than one.
 * {@code VersioningEngine.append} reads {@link #branch()}, {@link #id()} and {@link #historyChain()} and nothing
 * else; it was handed a decoded {@code Version} whose snapshot measured 652 MB at 2,663 albums, and which it
 * never looked at.
 *
 * <h2>Why a type of its own rather than a {@code Version} with nulls in it</h2>
 *
 * <p>Because a {@code Version} with a null snapshot is a real thing — most versions have none — so a caller
 * handed one cannot tell "this version stores no snapshot" from "this object was built without reading it".
 * Nulling the change package too would make the difference invisible and the mistake silent: code that reached
 * for either would compile, pass on a provider that fills them in, and fail on the one that does not. A
 * separate type makes the question unaskable.
 *
 * @param id this version's id
 * @param branch the branch it was committed on
 * @param sequence its position in the project's version sequence
 * @param previous its parent, or null for the root version
 * @param mergedFrom the second parent of a cross-branch merge, or null
 * @param historyChain option D's folded chain, or null for a version written before chains existed — a
 *     distinction kept rather than defaulted, for the reason {@link Version} gives: a version with no chain
 *     cannot be compared, and inventing one here would make an unverifiable version look verified
 */
public record VersionHeader(VersionId id, String branch, int sequence, VersionId previous,
                            VersionId mergedFrom, String historyChain) {

    public VersionHeader {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(branch, "branch");
    }

    /** The header of a version already in hand, for providers and callers that have the whole thing. */
    public static VersionHeader of(Version version) {
        return new VersionHeader(version.id(), version.branch(), version.sequence(), version.previous(),
                version.mergedFrom(), version.historyChain());
    }

    @Override
    public String toString() {
        return "VersionHeader[" + id.value() + "@" + sequence + " on " + branch + "]";
    }
}
