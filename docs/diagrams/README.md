# EMFStore-NG — Rendered Diagrams

Pre-rendered SVGs of the Mermaid diagrams in
[`../EMFStore-NG-Specification.md`](../EMFStore-NG-Specification.md). Regenerate
from the spec's Mermaid blocks if the diagrams change. A few diagrams are sourced
from the [design notes](../design/) instead of the spec — those are listed
separately below.

## Benchmark suite index

The §14.9 performance & concurrency benchmarks at a glance, grouped by the dimension each
stresses (full descriptions in
[the spec](../EMFStore-NG-Specification.md#149-performance--concurrency-benchmarks)):

![Benchmark suite index — every benchmark grouped by dimension](benchmark-index.svg)

## Spec diagrams

| Diagram | Spec section | Size (px) |
|---------|--------------|-----------|
| [architecture-overview.svg](architecture-overview.svg) | §3 Architecture Overview | 910 × 1386 |
| [client-tiers.svg](client-tiers.svg) | §3.2 Client Core SDK & Frontends | 863 × 1544 |
| [operation-taxonomy.svg](operation-taxonomy.svg) | §4.2 Operation Taxonomy | 1470 × 1038 |
| [version-model.svg](version-model.svg) | §4.3 Version Model | 880 × 1056 |
| [change-tracking.svg](change-tracking.svg) | §5.2 Change Tracking (command stack) | 1087 × 645 |
| [change-recording-backends.svg](change-recording-backends.svg) | §5.4 Change-Recording Backends (transactional sequence) | 1173 × 718 |
| [change-recording-backends-comparison.svg](change-recording-backends-comparison.svg) | §5.4 Change-Recording Backends (four backends side by side) | 1368 × 812 |
| [project-lifecycle.svg](project-lifecycle.svg) | §6.1 Project Lifecycle | 422 × 544 |
| [commit-protocol.svg](commit-protocol.svg) | §7.1 Commit | 789 × 606 |
| [update-protocol.svg](update-protocol.svg) | §7.2 Update | 855 × 1203 |
| [sync-protocol.svg](sync-protocol.svg) | §7.3 Sync | 548 × 521 |
| [conflict-detection-strategies.svg](conflict-detection-strategies.svg) | §8.3 Conflict Detection Strategies | 691 × 548 |
| [merge-decisions.svg](merge-decisions.svg) | §9.1 Merge Decisions | 276 × 911 |
| [merge-sequence.svg](merge-sequence.svg) | §9.3 Merge Sequence | 1067 × 650 |
| [authentication-authorization.svg](authentication-authorization.svg) | §10 Authentication & Authorization | 895 × 324 |
| [repository-mining.svg](repository-mining.svg) | §11 Repository Mining / Update Event | 1605 × 377 |
| [persistence-providers.svg](persistence-providers.svg) | §12 Persistence Providers | 1285 × 396 |
| [administration-architecture.svg](administration-architecture.svg) | §13.1 Administration Architecture | 1045 × 953 |
| [performance-tuning-metrics.svg](performance-tuning-metrics.svg) | §13.3.1 Performance-Tuning Metrics | 1152 × 302 |
| [metamodel-migration-cambium.svg](metamodel-migration-cambium.svg) | §13.4 Metamodel Evolution (Cambium) | 919 × 760 |
| [operation-history-migration.svg](operation-history-migration.svg) | §13.5 Operation-History Migration (commute check) | 1440 × 313 |
| [trust-boundary.svg](trust-boundary.svg) | §14.1 Server-side Operation Validation | 1307 × 831 |
| [large-model-partitioning.svg](large-model-partitioning.svg) | §14.4 Large-Model Partitioning (Tessera) · design note: [reserved-structure-metamodel](../design/reserved-structure-metamodel.md) | 948 × 626 |
| [update-notifications.svg](update-notifications.svg) | §14.5 Live Update Notifications | 819 × 446 |
| [benchmark-harnesses.svg](benchmark-harnesses.svg) | §14.9 Performance & Concurrency Benchmarks (two-harness split) | 2041 × 588 |
| [benchmark-index.svg](benchmark-index.svg) | §14.9 Benchmark Suite Index (all benchmarks by dimension) | 1196 × 1509 |
| [example-metamodel-evolution.svg](example-metamodel-evolution.svg) | Appendix B.1 Worked Example — metamodel evolution | 576 × 330 |
| [example-commute-check.svg](example-commute-check.svg) | Appendix B.5 Worked Example — commute check | 1221 × 198 |

## From the design notes

| Diagram | Source note | Size (px) |
|---------|-------------|-----------|
| [reserved-structure-metamodel.svg](reserved-structure-metamodel.svg) | [reserved-structure-metamodel](../design/reserved-structure-metamodel.md) — the reserved structure metamodel (`ProjectStructure` / `Folder` / `Model`) | 522 × 620 |

### Vellum Offline Client

Full set of the diagrams in [`../design/vellum-offline-client.md`](../design/vellum-offline-client.md).

| Diagram | Section | Size (px) |
|---------|---------|-----------|
| [vellum-offline-client-architecture.svg](vellum-offline-client-architecture.svg) | §3 — Workspace layer over the Core SDK | 3329 × 604 |
| [vellum-offline-client-domain-model.svg](vellum-offline-client-domain-model.svg) | §4 — core concepts (class diagram) | 1454 × 932 |
| [vellum-offline-client-store-layout.svg](vellum-offline-client-store-layout.svg) | §5.1 — managed-store on-disk layout | 1206 × 454 |
| [vellum-offline-client-open-recover.svg](vellum-offline-client-open-recover.svg) | §5.3 — open / offline-recover flow | 2669 × 298 |
| [vellum-offline-client-directory-tree.svg](vellum-offline-client-directory-tree.svg) | §6.1 — folder overlay (`ProjectStructure`/`Folder`/`Model`) | 716 × 478 |
| [vellum-offline-client-collision-surfaces.svg](vellum-offline-client-collision-surfaces.svg) | §6.5.2 — three collision surfaces | 1004 × 798 |
| [vellum-offline-client-projectspace-lifecycle.svg](vellum-offline-client-projectspace-lifecycle.svg) | §7.1 — project-space lifecycle | 1048 × 664 |
| [vellum-offline-client-sync-sequence.svg](vellum-offline-client-sync-sequence.svg) | §7.2 — commit / update / sync sequence | 1752 × 964 |
| [vellum-offline-client-conflict-inbox.svg](vellum-offline-client-conflict-inbox.svg) | §8.2 — unified conflict inbox | 1478 × 294 |
| [vellum-offline-client-merge-preview.svg](vellum-offline-client-merge-preview.svg) | §8.5 — speculative merge preview | 1009 × 547 |
| [vellum-offline-client-bundle-layout.svg](vellum-offline-client-bundle-layout.svg) | §9.2 — export-bundle container | 1187 × 454 |
| [vellum-offline-client-import-trust-boundary.svg](vellum-offline-client-import-trust-boundary.svg) | §9.6 — import as a trust boundary | 2584 × 517 |
| [vellum-offline-client-live-layer.svg](vellum-offline-client-live-layer.svg) | §10.1 — live layer over the durable core | 1782 × 298 |
| [vellum-offline-client-event-pull.svg](vellum-offline-client-event-pull.svg) | §10.3 — L1 event-driven pull | 1440 × 737 |
| [vellum-offline-client-speculative-shadow.svg](vellum-offline-client-speculative-shadow.svg) | §10.6 — L3 speculative shadow layer | 639 × 430 |
| [vellum-offline-client-offline-live-transitions.svg](vellum-offline-client-offline-live-transitions.svg) | §10.7 — offline / live transitions | 576 × 640 |
| [vellum-offline-client-secret-residency.svg](vellum-offline-client-secret-residency.svg) | §13.2 — where each secret lives | 1199 × 396 |
| [vellum-offline-client-offline-auth.svg](vellum-offline-client-offline-auth.svg) | §13.4 — auth across the offline gap | 1017 × 912 |
| [vellum-offline-client-implementation-plan.svg](vellum-offline-client-implementation-plan.svg) | §16 — phased implementation plan | 1755 × 142 |
| [vellum-offline-client-code-structure.svg](vellum-offline-client-code-structure.svg) | Appendix A — package & dependency boundaries | 1604 × 529 |

## Web cookbook diagrams

Integration-facing diagrams from [`../vellum-web-cookbook.md`](../vellum-web-cookbook.md) — what an SPA developer
wires together, rather than how the engine is built internally (that is the offline-client set above).

| Diagram | Section | Size (px) |
|---------|---------|-----------|
| [vellum-web-integration-components.svg](vellum-web-integration-components.svg) | What you wire together — ownership across app / adapter / client / worker | 1440 × 1093 |
| [vellum-web-state-residency.svg](vellum-web-state-residency.svg) | §4 — where each piece of local state lives, and which call reads it | 1883 × 599 |
| [vellum-web-workspace-lifecycle.svg](vellum-web-workspace-lifecycle.svg) | §3 — the workspace lifecycle, with the verb driving each transition | 892 × 1152 |
