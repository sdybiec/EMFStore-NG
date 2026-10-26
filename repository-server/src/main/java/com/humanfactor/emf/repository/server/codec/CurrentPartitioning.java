package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * The partition assignment in effect while a snapshot is being written — the input FORMAT_5 carries and that no
 * signature between the commit and the encoder mentions.
 *
 * <h2>Ambient, for the reason the progress counter is</h2>
 *
 * {@code BinaryVersionCodec} reaches its work counter the same way, through {@code CurrentWork}, and records why:
 * "nothing between the client and this line carries a progress argument". An assignment has the identical shape.
 * {@code VersionCodec.sizeOf} and {@code encodeTo} are the two methods a store calls, {@code
 * EncryptingVersionCodec} <b>decorates</b> both, and threading an assignment through would widen the interface
 * every codec implements and every decorator forwards — to carry something only one format has and only one
 * caller can supply.
 *
 * <h2>And the scope is the correctness guard, not a check inside it</h2>
 *
 * Phase 2 established that an assignment must be computed only where a <em>new</em> snapshot is being stored:
 * {@code encode} has six call sites in this module, and two re-encode a decoded historical version, where a
 * freshly computed assignment would apply today's declaration to a snapshot written under another. The
 * measurement then found those same two call sites are also the expensive ones — the second walk costs 2.13× the
 * encode against 0.41× on the commit path.
 *
 * <p>So the rule is enforced by <b>where a scope is opened</b> rather than by a condition the encoder evaluates.
 * A re-encode never enters one, so it writes "no declaration" by construction; nothing in the codec has to know
 * what kind of call it is in, and no future call site can get the answer wrong by forgetting a flag. The thing
 * it could get wrong — opening a scope around a re-encode — is visible at the call site rather than buried.
 *
 * <p>Both {@code sizeOf} and {@code encodeTo} must see the same assignment, because the store sizes a buffer
 * from the first and fills it with the second and refuses a buffer that is not exactly full. One scope around
 * both is therefore not a convenience; a scope around only the second would store a blob the size computation
 * never saw.
 */
public final class CurrentPartitioning {

    private CurrentPartitioning() {
    }

    /**
     * One snapshot's assignment: the declaration it was computed under, and each element's partition-root id.
     *
     * @param fingerprint the containment/fragmenting declaration's fingerprint, carried so a reader can refuse a
     *                    stale one
     * @param roots       each element's partition-root id; an element absent from the map is its own root
     */
    public record Assignment(String fingerprint, Map<ModelElementId, ModelElementId> roots) {

        public Assignment {
            Objects.requireNonNull(fingerprint, "fingerprint");
            roots = Map.copyOf(Objects.requireNonNull(roots, "roots"));
        }
    }

    /**
     * The one spelling of a declaration's fingerprint — <b>the writer's and every reader's.</b>
     *
     * <p>This has to be shared rather than re-derived, and the failure mode if it is not is the quiet kind: a
     * reader that normalised the two feature lists differently — a different separator, unsorted, or keeping a
     * blank — computes a fingerprint that never equals a stored one, so <em>every</em> snapshot reads as
     * partitioned under a stale declaration and every partition-scoped read silently falls back to a whole-project
     * one. Nothing fails; the feature just stops working. One method, called from both sides.
     *
     * <p>Order-insensitive and blank-tolerant by construction, because a republished declaration naming the same
     * features in another order is the same declaration and must not invalidate stored assignments.
     *
     * @param containmentFeatures the project's published containment features, comma-separated; may be null
     * @param fragmentingFeatures those of them that cut, comma-separated; may be null
     */
    public static String fingerprintOf(String containmentFeatures, String fragmentingFeatures) {
        return "c=" + String.join(",", new TreeSet<>(featuresOf(containmentFeatures)))
                + ";f=" + String.join(",", new TreeSet<>(featuresOf(fragmentingFeatures)));
    }

    /** A declaration's feature names, split and trimmed; empty for null or blank. Shared for {@link #fingerprintOf}'s reason. */
    public static Set<String> featuresOf(String commaSeparated) {
        if (commaSeparated == null || commaSeparated.isBlank()) {
            return Set.of();
        }
        Set<String> features = new java.util.LinkedHashSet<>();
        for (String feature : commaSeparated.split(",")) {
            if (!feature.isBlank()) {
                features.add(feature.trim());
            }
        }
        return features;
    }

    /** A scope that restores the prior assignment on {@link #close()} (nesting-safe). */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    private static final ThreadLocal<Assignment> CURRENT = new ThreadLocal<>();

    /** The assignment in effect, or {@code null} when none is — which is the ordinary case and not an error. */
    public static Assignment current() {
        return CURRENT.get();
    }

    /**
     * Makes {@code assignment} the one in effect until the returned scope is closed; {@code null} runs with none.
     *
     * <p>Use with try-with-resources at the call site that is storing a new snapshot and can say what the
     * partitions are. The prior value is restored rather than cleared, so a nested write does not silently
     * inherit or discard an outer one.
     */
    public static Scope enter(Assignment assignment) {
        Assignment prior = CURRENT.get();
        if (assignment == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(assignment);
        }
        return () -> {
            if (prior == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(prior);
            }
        };
    }
}
