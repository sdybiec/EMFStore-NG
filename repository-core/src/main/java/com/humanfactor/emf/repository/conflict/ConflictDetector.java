package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Conflict-detection context (spec §8.3): applies a {@link ConflictDetectionStrategy} to
 * detect conflicts between a set of incoming and local operations, and to compute the
 * transitive closure of the {@code requires} relation used by merging (spec §8.4).
 *
 * <p>The strategy is swappable at runtime via {@link ConflictDetectionConfig}.
 *
 * <p>{@link #detect} can optionally be accelerated by a reservation {@link ReservationIndex} — see
 * {@link #reservationBacked}: candidate pairs are found in O(n) by footprint intersection and only those are
 * graded by the strategy. {@code conflicts}/{@code requires} are unchanged, so a reservation-backed detector is
 * a transparent drop-in wherever a {@code ConflictDetector} is used (the sync gate and the {@code Merger}).
 */
public final class ConflictDetector {

    private final ConflictDetectionConfig config;
    private final FeatureConflictPolicy candidatePolicy; // non-null → detect() uses the reservation index

    public ConflictDetector(ConflictDetectionStrategy strategy) {
        this(new ConflictDetectionConfig(strategy));
    }

    public ConflictDetector(ConflictDetectionConfig config) {
        this(config, null);
    }

    private ConflictDetector(ConflictDetectionConfig config, FeatureConflictPolicy candidatePolicy) {
        this.config = config;
        this.candidatePolicy = candidatePolicy;
    }

    /**
     * A detector whose {@link #detect} finds candidate pairs through the reservation inverted index
     * ({@link ReservationIndex}, O(n)) and grades them with the fine-grained strategy under {@code policy}. It
     * produces the same conflicts as {@code new ConflictDetector(new FineGrainedConflictStrategy(policy))} — the
     * index keying is a sound over-approximation, so only non-conflicting pairs are skipped — with fewer
     * comparisons. {@code requires} and the merge decision building are unchanged; this is the hybrid landing for
     * the reservation engine (spec §8.3).
     */
    public static ConflictDetector reservationBacked(FeatureConflictPolicy policy) {
        return reservationBacked(policy, java.util.Set.of());
    }

    /**
     * As {@link #reservationBacked(FeatureConflictPolicy)}, additionally surfacing the bidirectional
     * opposite-endpoint conflict (spec §8.5) for the reference features named single-valued in
     * {@code singleValuedOpposites} — the grading strategy carries the opposite overlay, and the reservation
     * index already makes the candidate (opposite operations share the target element). So the sync gate and the
     * {@code Merger} surface opposite conflicts too. Source the set from
     * {@code EmfModelMapper.singleValuedReferenceFeatures}.
     */
    public static ConflictDetector reservationBacked(FeatureConflictPolicy policy,
                                                     java.util.Set<String> singleValuedOpposites) {
        return new ConflictDetector(
                new ConflictDetectionConfig(new FineGrainedConflictStrategy(policy, singleValuedOpposites)), policy);
    }

    public ConflictDetectionConfig config() {
        return config;
    }

    /**
     * This detector with {@code overlay} applied to the per-feature policy it grades under — and to its reservation
     * index's policy, when it is {@link #reservationBacked}, so candidate finding and grading stay in step.
     *
     * <p>Only a {@link FineGrainedConflictStrategy} has a per-feature policy. Any other strategy is returned as it
     * is, and that is the safe direction: the one that ships besides it, {@link AlwaysTrueConflictStrategy}, already
     * conflicts on everything, which no rule could raise and no relaxation should lower.
     */
    public ConflictDetector withFeaturePolicy(java.util.function.UnaryOperator<FeatureConflictPolicy> overlay) {
        if (!(config.strategy() instanceof FineGrainedConflictStrategy fineGrained)) {
            return this;
        }
        FineGrainedConflictStrategy overlaid = fineGrained.withPolicy(overlay.apply(fineGrained.policy()));
        return new ConflictDetector(new ConflictDetectionConfig(overlaid),
                candidatePolicy == null ? null : overlay.apply(candidatePolicy));
    }

    public Severity conflicts(AbstractOperation a, AbstractOperation b) {
        return config.strategy().conflicts(a, b);
    }

    public boolean requires(AbstractOperation a, AbstractOperation b) {
        return config.strategy().requires(a, b);
    }

    /**
     * All conflicts between the incoming and local operation sets. When this detector is
     * {@link #reservationBacked}, each local op is graded only against its reservation candidates (in incoming
     * order, so the result is identical); otherwise every pair is graded.
     */
    public ConflictResult detect(List<AbstractOperation> incoming, List<AbstractOperation> local) {
        List<Conflict> conflicts = new ArrayList<>();
        if (candidatePolicy != null) {
            ReservationIndex index = new ReservationIndex(incoming, candidatePolicy);
            for (AbstractOperation l : local) {
                for (AbstractOperation i : index.candidatesFor(l)) {
                    Severity s = conflicts(l, i);
                    if (s.isConflict()) {
                        conflicts.add(new Conflict(l, i, s));
                    }
                }
            }
            return new ConflictResult(conflicts);
        }
        for (AbstractOperation l : local) {
            for (AbstractOperation i : incoming) {
                Severity s = conflicts(l, i);
                if (s.isConflict()) {
                    conflicts.add(new Conflict(l, i, s));
                }
            }
        }
        return new ConflictResult(conflicts);
    }

    /**
     * The transitive closure of operations from {@code universe} that {@code op}
     * requires — directly or through intermediate requirements (spec §8.4). Uses object
     * identity, so equal-but-distinct operations are treated separately.
     */
    public Set<AbstractOperation> requiresClosure(AbstractOperation op, List<AbstractOperation> universe) {
        Set<AbstractOperation> required = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<AbstractOperation> work = new ArrayDeque<>();
        work.add(op);
        while (!work.isEmpty()) {
            AbstractOperation current = work.poll();
            for (AbstractOperation candidate : universe) {
                if (candidate == current) {
                    continue;
                }
                if (requires(current, candidate) && required.add(candidate)) {
                    work.add(candidate);
                }
            }
        }
        return required;
    }
}
