package com.humanfactor.emf.repository.drift;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;

import java.util.List;

/**
 * <b>A running hash over the operation history</b> — option D of {@code docs/design/detecting-model-drift.md}.
 * Each committed operation is folded into a chain value carried on every version; a client folds the operations
 * it applies and compares.
 *
 * <h2>What it catches, and the thing it must never be read as catching</h2>
 * It catches a <b>dropped or reordered version in transit</b>: the chain is order-dependent by construction, so
 * an operation sequence that is missing a commit, or replays two out of order, produces a different value at
 * every subsequent version.
 *
 * <p>It does <b>not</b> catch a state divergence, and that limit is not a gap to be closed later — it is what
 * this mechanism is:
 *
 * <blockquote><b>A history digest is not a state digest.</b> Two parties that have seen the same operations have
 * not thereby been shown to hold the same model. A buggy apply, a transpile divergence, or out-of-band local
 * corruption leaves the chains <em>identical</em> and the models different.</blockquote>
 *
 * <p>That is asserted, not merely written down: {@code HistoryChainTest} corrupts a replica behind the operation
 * layer and requires the chains to still agree. The state digest ({@link ProjectDigest}) is what covers that
 * case, and the two are complementary rather than alternatives — the note calls D "the attractive wrong answer"
 * precisely because it looks like a cheaper substitute for B and C, and is not one.
 *
 * <h2>Why the fold is per operation, not per change package</h2>
 * The obvious design folds one value per commit. It is unimplementable on the client, and the wire format is what
 * settles it: {@code UpdateSpan.operations()} is a <b>flat</b> list of the operations between a client's base and
 * head, <em>not</em> grouped by version. A client applying a span cannot see where one commit's package ends and
 * the next begins, so a per-package chain is one only the server could ever compute — and a checksum only one
 * side can compute is not a checksum.
 *
 * <p>Folding per operation costs nothing extra and is strictly finer: it detects a reordering <em>within</em> a
 * package as well as across versions. The version boundaries stop mattering, which is what makes the same value
 * reachable from both sides.
 *
 * <h2>Why the log message is not folded in</h2>
 * Same reason, and it is worth stating because including it looks like free strength. A change package carries a
 * {@link com.humanfactor.emf.repository.change.LogMessage} — author, timestamp, text — and an update span does
 * not carry it. A chain over the log message would be one a client could never reproduce. The chain covers what
 * the client actually receives and replays: the operations, in order.
 *
 * <h2>Cost</h2>
 * The reason this is affordable where option A was not: folding is <b>O(the change package)</b>, never O(the
 * model). A commit hashes the operations it already holds in memory — no resolve, no materialisation, no
 * canonical form of the whole project. That is the difference between a mechanism that can sit on the commit
 * path and one that measured 4.5× the commit critical section.
 */
public final class HistoryChain {

    /** The marker every chain value carries, so a stored value says what produced it. */
    public static final String PREFIX = "chain1:";

    /**
     * The chain of an empty history — the value the root version folds onto.
     *
     * <p>A domain-separated constant rather than the empty string or a hash of nothing. Two hash constructions
     * that seed from the same generic value can be made to collide across purposes; naming the purpose in the
     * seed costs one string and removes the question.
     */
    public static final String EMPTY = PREFIX + Sha256.ofUtf8("vellum:history-chain:v1:empty");

    private HistoryChain() {
    }

    /**
     * Folds {@code operations} onto {@code chain}, in the order given, returning the new chain value.
     *
     * <p>Order is load-bearing in both directions: the operations must be folded in commit order (which is the
     * order an {@code UpdateSpan} delivers them, oldest first), and folding them in any other order is what this
     * mechanism exists to notice.
     *
     * @param chain the chain value to fold onto — {@link #EMPTY} for a history with nothing in it yet
     * @param operations the operations to fold, oldest first; an empty list returns {@code chain} unchanged
     */
    public static String fold(String chain, List<AbstractOperation> operations) {
        String current = chain == null ? EMPTY : chain;
        if (operations == null) {
            return current;
        }
        for (AbstractOperation op : operations) {
            current = foldOne(current, op);
        }
        return current;
    }

    /**
     * Folds one operation. Separate from {@link #fold} so a caller streaming operations one at a time reaches the
     * same value as one holding a list — the two must not be different code paths.
     */
    public static String foldOne(String chain, AbstractOperation operation) {
        String previous = chain == null ? EMPTY : chain;
        // The separator matters. Concatenating without one lets two different (chain, operation) pairs produce
        // the same input bytes, which is a collision manufactured by the encoding rather than found in the hash.
        // A newline cannot appear in the previous value (it is prefix + hex) and Json.write escapes it inside
        // strings, so it delimits unambiguously.
        return PREFIX + Sha256.ofUtf8(previous + "\n" + canonicalOperation(operation));
    }

    /**
     * One operation's canonical text — the same encoding the state digest uses for model content.
     *
     * <p>Through {@link WireCodec#encodeOp} rather than any reading of the operation's own fields, for the reason
     * {@link ProjectDigest} gives about {@code encodeElement}: the hard part of "what is this value, exactly?"
     * — the kind tag that makes {@code Integer 1} and {@code Long 1} different content — is already solved there
     * and already tested on both transports. Canonicalised through {@link CanonicalForm} so there is one answer
     * to that question in this package rather than two.
     */
    static String canonicalOperation(AbstractOperation operation) {
        return Json.write(CanonicalForm.canonical(WireCodec.encodeOp(operation)));
    }
}
