# EMFStore-NG — Implementation Status

Implementation of the design in
[`docs/EMFStore-NG-Specification.md`](docs/EMFStore-NG-Specification.md), following
its phased plan (spec §17).

## Build

Maven, **Java 17+** (consistent with the sibling Cambium and Tessera frameworks):

```bash
mvn test        # compile + run the test suite
mvn package     # build the jar
```

- Group `com.humanfactor.emf`, artifact `emfstore`, base package
  `com.humanfactor.emf.emfstore`.

## Progress

| Phase (spec §17) | Status |
|------------------|--------|
| **0 — Foundations**: operation model + `apply`/`reverse`/`canonize` + axiom tests | ✅ in progress (this commit) |
| 1 — Client change tracking (Core SDK) | ⏳ |
| 2 — Server versioning & persistence | ⏳ |
| 3–11 | ⏳ |

## Module layout (current)

```
src/main/java/com/humanfactor/emf/emfstore/
  model/        ModelElementId, ModelElement, Project (interface), InMemoryProject
  operation/    AbstractOperation → FeatureOperation → Attribute/Reference…,
                CreateDeleteOperation, CompositeOperation  (the §4.2 taxonomy)
  change/       ChangePackage, LogMessage  (§4.3)
src/test/java/...   operation-algebra axiom tests (§4.2, §8)
```

## Design note — operation core is EMF-independent (for now)

The operation algebra (spec §4.2) is defined over the abstract attributed-graph model
(spec §4.1), independent of any concrete metamodel. Phase 0 therefore implements it as
plain Java against a `Project` interface, with `InMemoryProject` as the reference
backing store. This keeps the algebra self-contained and unit-testable without EMF
code generation.

The **EMF/Ecore binding** — an EMF-`Resource`-backed `Project`, notification-driven
change recording (spec §5), and Cambium/Tessera integration — arrives with the
model-integration layer in later phases, implementing the same interfaces.

## What Phase 0 verifies (18 tests)

- `ModelElementId`: uniqueness, deterministic derivation (spec §13.5 / Appendix B).
- Each operation's `apply` effect and application robustness (no-op when the target
  is absent, spec §8).
- Algebra axioms: reverse determinism `(o⁻¹)⁻¹ = o` and cancellation
  `(m + o) + o⁻¹ = m` across all operation types, including composites.
