package com.humanfactor.emf.repository.validate;

/**
 * A {@link ModelValidator} that can <b>describe what it checks</b> as data (§14.1, ADR 0019 slice 6) — so a
 * server can hand a client the same schema it enforces, and the client can check an edit without a round trip.
 *
 * <h2>Why this is a capability and not a method on every validator</h2>
 * A {@code ModelValidator} is an arbitrary predicate over a {@link com.humanfactor.emf.repository.model.Project}
 * — a registry entry can be a lambda, a Rubric validator, or a rule written by hand — and there is no general
 * way to turn one into data. Putting a {@code schema()} on the interface would force every implementation either
 * to invent a projection or to return something empty, and an empty projection is the dangerous answer: a client
 * reads "no constraints" where the truth is "this one cannot say".
 *
 * <p>So describing oneself is opt-in, and a validator that does not implement this is reported as
 * <em>undescribable</em> rather than as unconstrained. {@code RepositoryService.conformanceSchemaOf} returns
 * empty for it, and a client must then read that as "ask the server" — which is what
 * {@code RepositoryService.dryRunConformance} is for, and why slice 6 has two halves rather than one.
 */
public interface ConformanceSchemaSource extends ModelValidator {

    /**
     * The metamodel this validator enforces, as data, or {@code null} when it cannot say.
     *
     * <p>Returning null is a legitimate answer for an implementation whose rules are only partly expressible —
     * better than a schema that describes some of them, which a client would treat as all of them.
     */
    ConformanceSchema conformanceSchema();
}
