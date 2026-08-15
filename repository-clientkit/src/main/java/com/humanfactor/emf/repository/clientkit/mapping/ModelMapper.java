package com.humanfactor.emf.repository.clientkit.mapping;

import com.humanfactor.emf.repository.model.Project;

/**
 * The seam between a metamodeling framework and Vellum's framework-neutral, operation-versioned core (ADR 0008).
 *
 * <p>Vellum stores a project as a {@link Project} — a generic graph of identity-bearing {@code ModelElement}s (a
 * stable {@code ModelElementId}, a type <em>name</em>, datatype-valued attributes, and object-valued references,
 * including containment and ordered many-valued features) — and versions it as change packages of fine-grained
 * operations. The core knows nothing of EMF or any other framework; a {@code ModelMapper} is the adapter that
 * projects a framework's in-memory model onto that neutral graph and back, under a metamodel identified by
 * {@link #metamodelId()}.
 *
 * <p><b>The structural contract.</b> The operation-based versioning underneath a mapping only works when the framework
 * the mapper adapts can present its instances with all of:
 * <ol>
 *   <li><b>stable, position-independent identity</b> per object — the linchpin of operation-based merge (is this the
 *       same object across branches?);</li>
 *   <li>a <b>named type</b> per object, drawn from a schema;</li>
 *   <li><b>named, typed features</b> — datatype attributes vs object references, distinguishable;</li>
 *   <li><b>containment</b> as a distinguished reference kind (one container per object);</li>
 *   <li><b>multiplicity and ordering</b> — single/many, and <em>ordered</em> many (the reason operations carry an
 *       index and a {@code move});</li>
 *   <li>an <b>identifiable metamodel</b> — a canonical id for the schema ({@link #metamodelId()}).</li>
 * </ol>
 * A framework that lacks stable identity (raw ASTs, position- or path-keyed trees) must supply an
 * identity-assignment layer before it can implement this seam — everything operation-based depends on (1).
 *
 * <p>The two directions mirror the two ways a project crosses this boundary. Both must round-trip: for any model
 * {@code m}, {@code toModel(toProject(m))} must be equivalent under the framework's own equality, and for any
 * mapper-produced {@code Project p}, {@code toProject(toModel(p))} must equal {@code p} element-for-element and
 * value-for-value — otherwise commit/checkout would not be lossless and operation diffs would drift.
 *
 * @param <M> the framework's in-memory model representation (e.g. an EMF {@code Resource}); opaque to the core, so the
 *            neutral kit never depends on the framework.
 */
public interface ModelMapper<M> {

    /**
     * The canonical identifier of the metamodel this mapper materializes — EMF's {@code EPackage} nsURI, a MOF
     * package URI, an ontology IRI, a schema name. This is the value Vellum persists with a project (ADR 0008) so the
     * checkout/open path can resolve the right mapper without prompting or inference.
     */
    String metamodelId();

    /**
     * Framework model → neutral {@link Project} (the <b>share / commit</b> direction): capture the live model as an
     * operation-versionable graph. Identity assigned here must be stable across calls for the same logical object, so
     * successive commits diff correctly.
     */
    Project toProject(M model);

    /**
     * Neutral {@link Project} → framework model (the <b>checkout / open</b> direction): materialize the versioned
     * graph as a live model, resolving each element's type <em>name</em> against this mapper's metamodel. Throws if
     * the {@code project} references a type or feature the metamodel does not define (a metamodel mismatch).
     */
    M toModel(Project project);
}
