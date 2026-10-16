package com.humanfactor.emf.repository.validation;

/**
 * Who is committing, as far as the commit seam can tell — the argument a {@link ConformancePolicy}
 * decides a posture from (spec §14.1).
 *
 * <p><b>Read the trust note before keying a policy on either field.</b> They are established
 * differently, and the difference is the whole security story of per-writer governance:
 *
 * <ul>
 *   <li>{@code owner} is <b>authenticated</b> when the commit arrived through
 *       {@code SecuredRepositoryService}, which passes the resolved session's own
 *       {@code username()} and cannot be given another. On the bare {@code RepositoryService} —
 *       an in-process embedder, a test — it is whatever the caller passed, and nothing checks it.
 *   <li>{@code declaredMetamodelId} is <b>always self-asserted</b>. A writer says which metamodel
 *       it was built against; the skew check refuses a declaration that is not the project's, so a
 *       <em>lie</em> is caught whenever the project recorded an id at all — but a writer that
 *       declares nothing is simply undeclared, and silence is not an identity.
 * </ul>
 *
 * <p>So: a policy that gives one writer a laxer posture than another is a real boundary behind
 * {@code SecuredRepositoryService} and a convention in front of it. A policy that keys on
 * {@code declaredMetamodelId} alone is telling untrusted writers how to get the lax path. That is
 * not a reason to avoid per-writer policy — it is the reason this record names which field is which
 * instead of handing over an opaque string.
 *
 * @param owner the committing identity; the authenticated session's username behind the secured
 *     façade, self-asserted otherwise, and null when the caller supplied none
 * @param declaredMetamodelId the metamodel id this writer declares it was built against, or null
 */
public record WriterIdentity(String owner, String declaredMetamodelId) {

    /** The writer of a commit that named neither — an in-process caller with nothing to declare. */
    public static final WriterIdentity ANONYMOUS = new WriterIdentity(null, null);

    /** Whether this writer named an owner at all, which is the weakest question worth asking. */
    public boolean named() {
        return owner != null && !owner.isBlank();
    }

    /** Whether this writer declared a metamodel id, true only of a build that knows to. */
    public boolean declares() {
        return declaredMetamodelId != null && !declaredMetamodelId.isBlank();
    }
}
