package com.humanfactor.emf.repository.security;

/**
 * Thrown when a tenant's data is accessed from a region other than the one it is pinned to
 * (production-readiness PROD-16, data residency). Enforces that data bound to a region never leaves it.
 *
 * <p>Maps to HTTP <b>451 Unavailable For Legal Reasons</b>, and the status is chosen rather than inherited:
 * 403 would say the caller's credentials are wrong, and a client whose correct remedy is to retry against the
 * right fleet has to be able to tell those two apart. {@link AccessDeniedException} is its neighbour here for
 * exactly that reason — same shape of refusal, different question answered.
 *
 * <h2>Why this lives in {@code repository-core} rather than beside {@code ResidencyRegistry}</h2>
 *
 * It used to be in {@code repository-server}'s {@code governance} package, where the registry that raises it
 * lives — and a client therefore could not name it. {@code RepositoryHttpClient} mapped 423, 429 and both
 * flavours of 503 to types and fell through to a generic {@code TransportException("server error 451: …")} for
 * this one, so the distinction the server took care to draw survived only as text inside a message. Every
 * other refusal both sides raise is one shared type in this module; this is now one too.
 *
 * <p>It is in {@code security} and not a new {@code governance} package here because that package exists in
 * {@code repository-server} and would then exist in both: the RCP bundles consume the SDK <em>by package</em>,
 * so a package split across two jars is the hazard ADR 0010's split-package firewall is about. The registry
 * stays where it is and raises this.
 *
 * <p>The move also puts the type on the <em>client's</em> classpath, which it was not on before — so an RPC
 * caller can at least name it. Whether the Hessian surface actually delivers it across the wire is a separate
 * question and is <b>not</b> asserted anywhere: that transport serialises exceptions rather than mapping
 * statuses, and no test here drives a residency refusal through it.
 */
public final class ResidencyViolationException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String tenant;
    private final String pinnedRegion;
    private final String nodeRegion;

    public ResidencyViolationException(String tenant, String required, String actual) {
        this("tenant '" + tenant + "' is pinned to region '" + required + "' but was accessed from '"
                + actual + "'", tenant, required, actual);
    }

    /**
     * Keeps the server's own wording when a client rebuilds this from a response.
     *
     * <p>The three-argument form is the server's and composes the message from the parts it knows. A client
     * has only what the response carried, and the message is where the refusal says <em>which</em> tenant is
     * pinned <em>where</em> — the three things a caller needs to pick another fleet. Restating it from the
     * status alone would lose all of them, which is what the untyped mapping did.
     */
    public ResidencyViolationException(String message) {
        this(message, null, null, null);
    }

    /**
     * The form a client uses when the response carried the {@code X-Vellum-Residency-*} headers: the server's
     * wording <em>and</em> the three parts as fields, so routing does not mean parsing prose.
     */
    public ResidencyViolationException(String message, String tenant, String pinnedRegion, String nodeRegion) {
        super(message);
        this.tenant = tenant;
        this.pinnedRegion = pinnedRegion;
        this.nodeRegion = nodeRegion;
    }

    /**
     * The tenant whose data was refused, or {@code null} when it is not known.
     *
     * <h2>Why these can be null, which is the same answer the 409 and 503 mappings give</h2>
     *
     * Server-side they are always set. Client-side they come from response headers, and a server that predates
     * them sends none — so a client reading these must handle absence, exactly as {@code X-Vellum-Conflict}
     * absent falls back to {@code CommitRejectedException} and {@code X-Vellum-Unavailable} absent falls back
     * to {@code NodeDrainingException}. The message is populated either way, so the fields are the structured
     * convenience and never the only copy.
     */
    public String tenant() {
        return tenant;
    }

    /** The region that tenant's data is pinned to — where a caller should retry — or {@code null}. */
    public String pinnedRegion() {
        return pinnedRegion;
    }

    /** The region of the node that refused, or {@code null}. */
    public String nodeRegion() {
        return nodeRegion;
    }
}
