package com.humanfactor.emf.repository.validation;

/**
 * What the server does about a conformance violation from a given writer (spec §14.1).
 *
 * <p>Three postures rather than a boolean, because "enforce the metamodel" is two separable
 * decisions — whether to <em>look</em>, and whether to <em>refuse</em> — and a developer adopting
 * governance usually wants the first before the second.
 *
 * <p>The ordering matters and is deliberate: {@link #OFF} costs nothing, {@link #FLAG} costs a
 * validation and cannot change the outcome of a commit, {@link #REJECT} costs the same validation
 * and can.
 */
public enum ConformancePosture {

    /**
     * Do not validate. Indistinguishable from an ungoverned project at the commit path, which is the
     * point: a project with a stored metamodel is not thereby governed, and a developer who wants
     * the artifact stored for distribution without paying to enforce it says so here.
     */
    OFF,

    /**
     * Validate and <b>record</b>, never refuse. The commit lands; the violations go to the
     * {@link ConformanceReport}.
     *
     * <p>The default, and not only because an accepted commit cannot lose a writer's work. ADR 0013's
     * load-bearing rule is that <em>a reject at or after the merge boundary is unsafe</em> — if one
     * replica's rebased state validates and another's does not, they diverge or a client wedges — and
     * the server's commit seam <em>is</em> at that boundary. {@code FLAG} is the posture that rule
     * permits unconditionally; {@link #REJECT} is the one that needs the writer population to be
     * uniform enough for every replica to agree.
     *
     * <p>Validation runs <b>after</b> the version is appended, so a validator that throws cannot take
     * a commit with it. It is still on the committing thread: flagging removes the refusal, not the
     * cost. Taking the cost off the commit path as well means re-resolving the committed version on a
     * background executor, which is a named follow-on rather than something this posture implies.
     */
    FLAG,

    /**
     * Validate and <b>refuse</b> a non-conformant commit, with no state change — the posture ADR 0013
     * step 4 built and the one to choose for a writer you do not control.
     *
     * <p>Two things to know before choosing it for every writer. It is a refusal at the merge boundary,
     * so it is safe only while every replica would refuse identically — which in practice means the
     * metamodel vintage is pinned, and {@code METAMODEL_SKEW} is what pins it. And a refusal is
     * whole-package: an offline-first client that queued a session's work learns at push time that
     * none of it is acceptable.
     */
    REJECT
}
