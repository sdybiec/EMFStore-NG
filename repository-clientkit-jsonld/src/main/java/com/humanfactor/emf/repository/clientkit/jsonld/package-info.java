/**
 * The opt-in JSON-LD layer of the offline client-kit (ADR 0009): the second, non-EMF implementation of the
 * framework-neutral {@link com.humanfactor.emf.repository.clientkit.mapping.ModelMapper} seam (ADR 0008).
 *
 * <p>{@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping} projects a
 * {@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument} — a JSON-LD document in expanded/nested form —
 * to and from a Vellum {@code Project}: {@code @id} is the stable identity, {@code @type} the element type,
 * {@code @context} the persisted metamodel id, embedding is containment, and {@code @list} an ordered feature. It binds
 * no JSON-LD parsing library, so producing a {@code JsonLdDocument} from JSON text (expansion, skolemization) is
 * upstream. The existence of this layer is the evidence that Vellum's core is framework-agnostic, not EMF-in-disguise.
 */
package com.humanfactor.emf.repository.clientkit.jsonld;
