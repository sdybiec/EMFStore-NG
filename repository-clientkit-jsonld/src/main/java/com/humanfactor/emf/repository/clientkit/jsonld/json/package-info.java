/**
 * Making plain JSON (not JSON-LD) first-class (ADR 0009, {@code docs/design/jsonschema-binding-seam.md}). A
 * {@link com.humanfactor.emf.repository.clientkit.jsonld.json.JsonBinding} supplies the three facts raw JSON omits —
 * identity, type, and the attribute/​reference/​containment split — and {@link
 * com.humanfactor.emf.repository.clientkit.jsonld.json.JsonLift} uses it to lift a plain-JSON tree into a
 * {@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument}, which the existing JSON-LD mapper projects to
 * a {@code Project}. This is the concrete realization of "first-class plain JSON converges on a thin JSON-LD": rather
 * than a parallel Project round-trip, plain JSON is bound into the identity-bearing shape and reuses the JSON-LD path.
 */
package com.humanfactor.emf.repository.clientkit.jsonld.json;
