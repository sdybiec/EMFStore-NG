package com.humanfactor.emf.repository.validation;

/**
 * Which {@link ConformancePosture} applies to a given writer on a given project (spec §14.1) — the
 * seam that makes server-side metamodel enforcement <b>optional per writer</b> rather than per
 * server.
 *
 * <p>Per writer because that is the granularity the mixed-fleet case actually has. One project can
 * be written by a build whose generated model code makes most non-conformance unrepresentable, and
 * by a hand-written or scripted client where none of that holds, at the same time. A per-server or
 * per-project switch forces one answer for both: pay for the trusted writer or trust the untrusted
 * one.
 *
 * <p>The server stays metamodel-agnostic <em>and</em> policy-agnostic: it asks this question and
 * acts on the answer. What a writer is allowed to be trusted <em>for</em> is the developer's
 * judgement, and {@link WriterIdentity} says plainly which of its fields a judgement can rest on.
 *
 * <p>Consulted once per commit, before any state is resolved, so {@link ConformancePosture#OFF}
 * costs a map lookup and nothing else. It must therefore be cheap and must not block.
 */
@FunctionalInterface
public interface ConformancePolicy {

    /**
     * The posture for {@code writer} committing to {@code projectId}.
     *
     * <p>Called on the commit path for every commit to a project that has a validator, including
     * merge commits. Never null; return {@link ConformancePosture#OFF} to decline to govern.
     */
    ConformancePosture postureFor(WriterIdentity writer, String projectId);

    /**
     * Validate every writer and refuse none — <b>the default</b>, for the reasons
     * {@link ConformancePosture#FLAG} gives.
     */
    ConformancePolicy FLAG_EVERY_WRITER = (writer, projectId) -> ConformancePosture.FLAG;

    /**
     * Refuse every writer's non-conformant commit: the posture ADR 0013 step 4 built, and what a
     * server behind untrusted clients wants once its writer population is uniform enough that every
     * replica refuses identically.
     */
    ConformancePolicy REJECT_EVERY_WRITER = (writer, projectId) -> ConformancePosture.REJECT;

    /** Govern nobody. Equivalent to installing no validator, and cheaper to read at a call site. */
    ConformancePolicy UNGOVERNED = (writer, projectId) -> ConformancePosture.OFF;

    /**
     * Refuse writers that do not declare a metamodel id and flag the ones that do.
     *
     * <p>The mixed-fleet shape, as a convenience and with its limit stated: a declaration is
     * self-asserted, so this trusts a writer's claim to be a known build. It is a reasonable default
     * for a fleet of first-party builds behind {@code SecuredRepositoryService} and the wrong one for
     * a public endpoint, where the posture should key on {@link WriterIdentity#owner} — which the
     * secured façade authenticates — or on nothing at all.
     */
    static ConformancePolicy flagDeclaredWritersAndRejectTheRest() {
        return (writer, projectId) ->
                writer.declares() ? ConformancePosture.FLAG : ConformancePosture.REJECT;
    }
}
