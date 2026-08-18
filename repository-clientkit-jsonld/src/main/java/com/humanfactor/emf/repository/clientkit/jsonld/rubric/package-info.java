/**
 * <b>Rubric</b> — Vellum's EMF-free JSON metamodel, as running code
 * ({@code docs/design/rubric-metamodel-grammar.md}). A {@link com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric}
 * is the parsed metamodel (classes, features, enums, datatypes, imports);
 * {@link com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricParser} loads one from JSON, enforcing the
 * grammar's structural rules (those {@code rubric.schema.json} validates) and the semantic rules it cannot express
 * (type-reference resolution, inheritance cycles, feature-name collisions). The model resolves feature <em>kinds</em>
 * across inheritance — the fidelity a raw instance leaves implicit — and
 * {@link com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricConflictPolicy} derives a
 * {@code FeatureConflictPolicy} from a Rubric's per-feature declarations.
 *
 * <p>Framework-neutral: pure JSON, no EMF. This is the option-B loader the
 * {@code docs/design/emfjson-binding-seam.md} note proposes, the structured companion to the value-inspecting
 * {@code EmfJson} instance lifter.
 */
package com.humanfactor.emf.repository.clientkit.jsonld.rubric;
