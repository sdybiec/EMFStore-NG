# ADR 0005 — Extract the opt-in client-kit EMF layer (`repository-clientkit-emf`)

- **Status:** Implemented
- **Date:** 2026-08-10
- **Deciders:** Vellum maintainers
- **Related:** [ADR 0001](0001-repository-module-split.md) (the core/client/server split, whose no-server invariant
  this extends one layer up), [ADR 0004](0004-offline-client-kit.md) (the offline client-kit this mirrors, and whose
  neutral-namespace / boundary-rule / TCK conventions it reuses),
  [vellum-rcp-index.md](../design/vellum-rcp-index.md) (M2 EMF onboarding through the kit)

---

## Context

ADR 0004 carved the SWT-free, **EMF-free** application layer into `repository-clientkit`, depending only on
`repository-client` and never on `repository-server`. The next reuse candidate is the **M2 EMF layer**: the code
that lets a client version an actual EMF model — map an `EObject` graph to the repository's neutral `Project`, and
turn ordinary EMF edits into recorded operations. `EmfOnboardingOverKitTest` already proves this works headless,
over a real HTTP server, through the kit's `ControllerSyncGateway`, with no reflective-editor UI. So the
client-facing EMF logic is reusable *in fact*; the question is how to **package** it so other non-RCP/SWT JVM
clients can depend on it without inheriting a server.

The blocker is where that code lived. `repository-emf` bundled two very different populations in one artifact:

1. **Client-side EMF logic** — pure, server-free translation between EMF and the repository's model: `EmfModelMapper`
   (`toProject`/`toResource`, XMI id ≡ `ModelElementId`), `ResourcePerModelMapper`, the value/type helpers
   (`EmfMaps`, `EmfEnums`, `EmfFeatureMaps`, `EmfTypes`, `EmfElementIds`, `EmfProject`, `EmfModelElement`,
   `EmfValidationConstraint`, `NotificationTranslator`), and the change recorders that translate EMF notifications /
   command-stack / transaction commits into operations (`NotificationChangeRecorder`, `CommandStackChangeRecorder`,
   `TransactionalChangeRecorder`). Its only heavy dependency is Ecore; it touches `repository-client`/`-core` but
   **not** `repository-server`.

2. **A server-side EMF façade** — `StructuredEmfRepository`, whose ~12 references into `repository.server`
   (`RepositoryService`, `SecuredRepositoryService`) are the module's *only* server coupling, plus a test tree that
   drives real Jetty/Hessian/H2. (The `cambium` model-migration and `tessera` partitioning strategies also stay:
   they implement server-tier SPIs — `repository.migration`, `repository.partition`.)

Because both lived in one Maven artifact, **any** consumer of the EMF mapper transitively dragged in
`repository-server` + Jetty — exactly the "kit must never depend on server" problem ADR 0001/0004 fought,
resurfacing at the EMF layer.

## Decision

Split `repository-emf` along that seam, reusing ADR 0004's conventions verbatim:

- New module **`repository-clientkit-emf`** (`com.humanfactor.emf:repository-clientkit-emf`, `jar`), holding
  population #1, namespace **`com.humanfactor.emf.repository.emf.* → com.humanfactor.emf.repository.clientkit.emf.*`**.
  It depends on **`repository-clientkit`** (hence the client tier, never the server) plus Ecore.
- `StructuredEmfRepository` (population #2) **stays in `repository-emf`**, which now depends on
  `repository-clientkit-emf` for the mapper it reuses. `cambium`/`tessera` stay too.
- **EMF is `compile`-scoped in the new module, `provided` was kept in `repository-emf`.** Depending on
  `repository-clientkit-emf` *is* opting into EMF, so a consumer gets Ecore transitively (Option B: EMF stays an
  opt-in *layer*, and the base `repository-clientkit` remains EMF-free for clients that never touch it).
- The no-server boundary is enforced, not just documented: `ModuleBoundaryTest` gains
  `theClientKitEmfLayerDependsOnTheClientTierNotTheServerFacade`, forbidding `..clientkit.emf..` from reaching
  `repository.server..`, `transport.http.server..`, **or `repository.emf..`** — the last being the specific
  regression this split prevents (the mapper importing `StructuredEmfRepository` would drag the server back in).
- A **round-trip conformance TCK** (`EmfMappingContract`) pins the mapping: it maps a model with a scalar attribute,
  an int, an `EEnum`, and a multi-valued containment (with explicit ids), round-trips the `Project` through an
  implementation-supplied path, and asserts every facet survived. It is run two ways — in-process
  (`InProcessEmfMappingConformanceTest`, the reference) and over a real server
  (`EmfMappingOverHttpConformanceTest` via a test-jar) — so the mapper and the wire path can never drift.

### Layering (unchanged invariant, one layer up)

```
repository-core ─▶ repository-client ─▶ repository-clientkit ─▶ repository-clientkit-emf ─▶ {non-RCP EMF clients}
                                    │                        (+ Ecore, compile)          └─▶ repository-emf (server EMF façade)
                                    └─────────────────────────────────────────────────────▶ repository-integration-tests (test)
```

`repository-clientkit-emf` never depends on `repository-server`; a non-RCP client that wants to version EMF models
adds **one** dependency and gets the mapper + recorders + Ecore, with no server/Jetty on its classpath.

## Options considered

- **(chosen) Split the module, EMF as an opt-in layer over the kit.** Clean dependency story, enforced by the
  boundary rule; the split was de-risked because `EmfOnboardingOverKitTest` already exercised only population #1.
- **Leave `repository-emf` as-is, document that EMF consumers "just don't use `StructuredEmfRepository`."** Rejected:
  the transitive `repository-server`/Jetty edge is real regardless of which classes you call.
- **Move only `StructuredEmfRepository` into an `emf.server` sub-package, keep the mapper in `repository.emf`.**
  Smaller diff, but the EMF client code would sit outside `..clientkit..`, missing ADR 0004's neutral namespace and
  its existing boundary machinery (the `..clientkit..` scan and `EXCLUDE_CLIENTKIT` import option both key on
  `clientkit/`, so the new package is covered for free). Rejected in favour of consistency.
- **A whole `repository-clientkit-emf-testkit` module for the TCK.** Rejected as premature (ADR 0004 deferred the
  same split); a test-jar delivers the two-implementation contract with no new module.

## Consequences

**What an EMF-aware non-RCP client reuses vs provides.** Reuses: `EmfModelMapper` (both directions), the value/type
helpers, and the three change recorders — the whole "version an EMF model" path, proven headless. Provides: its own
`EPackage` metamodels, an EMF runtime (transitive), and (as under ADR 0004) presentation + a thread marshaller.

**EMF version coupling.** Pinning Ecore in a shared module forces one EMF version on JVM consumers; keeping it out
of the base kit means non-EMF clients are unaffected, and the RCP target platform already supplies EMF as real OSGi
bundles, so the new jar bnd-wraps in exactly as `repository-clientkit` does.

**Non-JVM clients.** As with ADR 0004, the reusable asset for a .NET/TS/native client is the *specification*, not
the Java jar: the wire/operation format plus the two invariants this layer encodes — **XMI element id ≡
`ModelElementId`**, and **EMF feature change ≡ the corresponding operation**. `repository-clientkit-emf` is the JVM
reference implementation of that spec, and `EmfMappingContract` is its executable form.

**Migration cost.** Mechanical and verified green: 14 main + 13 test classes moved (package rename only), two
staying files (`StructuredEmfRepository`, `CambiumMigrationStrategy`) repointed to the new package, and the
mapper-class imports in `repository-integration-tests` rewritten (leaving `StructuredEmfRepository` on its original
package). The moved module's 50 unit tests plus the two-way round-trip TCK pass, and the full reactor is green.

**Deferred, intentionally.** (1) A JPMS `module-info` is still deferred reactor-wide. The artifact's automatic
module name is `repository.clientkit.emf`, derived from the jar's file name rather than pinned by an
`Automatic-Module-Name` header — not "stable", as this line used to say (see ADR 0011's status). (2) Generalizing the `editor` (EMF-editor selection) package
in `repository-clientkit` is still left for when a non-EMF client needs it (unchanged from ADR 0004). (3) Splitting
the change recorders (`command-stack`, `transaction`) behind their EMF-edit/-transaction dependencies is left until
a consumer needs the mapper without them — today they carry no extra dependency beyond Ecore.
