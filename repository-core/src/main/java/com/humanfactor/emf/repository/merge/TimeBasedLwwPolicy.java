package com.humanfactor.emf.repository.merge;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolves conflicts on last-writer-wins features (ADR 0009 <b>Tier B</b>) by the <b>commit time</b> of each side: the
 * later writer's value is kept, with no user prompt. Like {@link JoinMergePolicy} (Tier A) it is a
 * {@link HeadlessMergePolicy} decorator that changes only <em>which side is kept</em> and delegates everything else, so
 * it composes into the existing merge unchanged — and the two tiers chain, e.g.
 * {@code new JoinMergePolicy(joins, new TimeBasedLwwPolicy(lww, fallback))}.
 *
 * <p>It takes over a decision only when it can resolve it exactly: a single-valued register on one
 * {@linkplain LwwFeatures#isLastWriterWins declared LWW feature} whose {@link Decision} carries both sides'
 * {@linkplain Decision#localCommitTime commit times}. Where Tier A compares <em>values</em> through a semilattice, Tier
 * B compares <em>timestamps</em> — the metadata a value join cannot see — which is why it reads them off the decision.
 * A decision with no commit metadata is reported to an {@link UnavailableListener} (so a declared-but-inert feature is
 * discoverable, mirroring Tier A's misfire hook) and then delegated. Equal timestamps break to a configured
 * {@link Tiebreak} side (defaulting to the incoming, the already-committed value).
 *
 * <p><b>Convergence caveat.</b> Two clients merging symmetrically see opposite local/incoming assignments, so a
 * timestamp <em>tie</em> broken by side is not commutative across clients; a totally-ordered tiebreak key (author id,
 * a dot) is the refinement that would make ties converge everywhere. Distinct timestamps always agree.
 */
public final class TimeBasedLwwPolicy implements HeadlessMergePolicy {

    /** How to resolve a decision whose two sides carry equal commit times. */
    public enum Tiebreak {
        /** Keep the incoming (already-committed) value — the default. */
        PREFER_INCOMING,
        /** Keep the local value. */
        PREFER_LOCAL
    }

    /**
     * Notified when a decision on a declared LWW feature lacks the commit metadata the policy needs — so the feature is
     * declared last-writer-wins but the merge was invoked without timestamps. The decision is delegated safely; this is
     * the diagnostic hook so an inert declaration is discoverable rather than invisibly ignored.
     */
    @FunctionalInterface
    public interface UnavailableListener {
        void onMetadataUnavailable(String feature);

        /** The default: ignore the missing metadata (the decision is still delegated). */
        UnavailableListener NONE = feature -> { };
    }

    private final LwwFeatures features;
    private final HeadlessMergePolicy fallback;
    private final Tiebreak tiebreak;
    private final UnavailableListener onUnavailable;

    public TimeBasedLwwPolicy(LwwFeatures features, HeadlessMergePolicy fallback) {
        this(features, fallback, Tiebreak.PREFER_INCOMING, UnavailableListener.NONE);
    }

    /** As {@link #TimeBasedLwwPolicy(LwwFeatures, HeadlessMergePolicy)}, with an explicit tie-break and diagnostic hook. */
    public TimeBasedLwwPolicy(LwwFeatures features, HeadlessMergePolicy fallback, Tiebreak tiebreak,
                              UnavailableListener onUnavailable) {
        this.features = Objects.requireNonNull(features, "features");
        this.fallback = Objects.requireNonNull(fallback, "fallback");
        this.tiebreak = Objects.requireNonNull(tiebreak, "tiebreak");
        this.onUnavailable = Objects.requireNonNull(onUnavailable, "onUnavailable");
    }

    @Override
    public MergeChoice decide(Decision decision) {
        return lastWriterChoice(decision).orElseGet(() -> fallback.decide(decision));
    }

    @Override
    public MergeResolution resolve(Decision decision) {
        // Delegate through resolve (not decide) so a downstream synthesizing (Tier C) policy keeps its richer resolution.
        return lastWriterChoice(decision).map(MergeResolution::of).orElseGet(() -> fallback.resolve(decision));
    }

    /** The later writer's side when this is a declared-LWW register with commit times on both sides; else empty. */
    private Optional<MergeChoice> lastWriterChoice(Decision decision) {
        return RegisterConflict.from(decision).flatMap(register -> {
            if (!features.isLastWriterWins(register.feature())) {
                return Optional.empty(); // not a last-writer-wins feature — leave it to the fallback
            }
            Instant localTime = decision.localCommitTime();
            Instant incomingTime = decision.incomingCommitTime();
            if (localTime == null || incomingTime == null) {
                onUnavailable.onMetadataUnavailable(register.feature()); // declared LWW but no timestamps to compare
                return Optional.empty();
            }
            int comparison = localTime.compareTo(incomingTime);
            if (comparison < 0) {
                return Optional.of(MergeChoice.ACCEPT_INCOMING); // incoming committed later
            }
            if (comparison > 0) {
                return Optional.of(MergeChoice.ACCEPT_LOCAL);    // local committed later
            }
            return Optional.of(tiebreak == Tiebreak.PREFER_LOCAL // equal times — a configured, deterministic tie-break
                    ? MergeChoice.ACCEPT_LOCAL
                    : MergeChoice.ACCEPT_INCOMING);
        });
    }
}
