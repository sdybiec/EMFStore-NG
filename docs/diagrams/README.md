# EMFStore-NG — Rendered Diagrams

Pre-rendered SVGs of the Mermaid diagrams in
[`../EMFStore-NG-Specification.md`](../EMFStore-NG-Specification.md). Regenerate
from the spec's Mermaid blocks if the diagrams change. A few diagrams are sourced
from the [design notes](../design/) instead of the spec — those are listed
separately below.

| Diagram | Spec section |
|---------|--------------|
| [architecture-overview.svg](architecture-overview.svg) | §3 Architecture Overview |
| [client-tiers.svg](client-tiers.svg) | §3.2 Client Core SDK & Frontends |
| [operation-taxonomy.svg](operation-taxonomy.svg) | §4.2 Operation Taxonomy |
| [version-model.svg](version-model.svg) | §4.3 Version Model |
| [change-tracking.svg](change-tracking.svg) | §5.2 Change Tracking (command stack) |
| [change-recording-backends.svg](change-recording-backends.svg) | §5.4 Change-Recording Backends (transactional sequence) |
| [change-recording-backends-comparison.svg](change-recording-backends-comparison.svg) | §5.4 Change-Recording Backends (four backends side by side) |
| [project-lifecycle.svg](project-lifecycle.svg) | §6.1 Project Lifecycle |
| [commit-protocol.svg](commit-protocol.svg) | §7.1 Commit |
| [update-protocol.svg](update-protocol.svg) | §7.2 Update |
| [sync-protocol.svg](sync-protocol.svg) | §7.3 Sync |
| [conflict-detection-strategies.svg](conflict-detection-strategies.svg) | §8.3 Conflict Detection Strategies |
| [merge-decisions.svg](merge-decisions.svg) | §9.1 Merge Decisions |
| [merge-sequence.svg](merge-sequence.svg) | §9.3 Merge Sequence |
| [authentication-authorization.svg](authentication-authorization.svg) | §10 Authentication & Authorization |
| [repository-mining.svg](repository-mining.svg) | §11 Repository Mining / Update Event |
| [persistence-providers.svg](persistence-providers.svg) | §12 Persistence Providers |
| [administration-architecture.svg](administration-architecture.svg) | §13.1 Administration Architecture |
| [metamodel-migration-cambium.svg](metamodel-migration-cambium.svg) | §13.4 Metamodel Evolution (Cambium) |
| [operation-history-migration.svg](operation-history-migration.svg) | §13.5 Operation-History Migration (commute check) |
| [trust-boundary.svg](trust-boundary.svg) | §14.1 Server-side Operation Validation |
| [large-model-partitioning.svg](large-model-partitioning.svg) | §14.4 Large-Model Partitioning (Tessera) · design note: [reserved-structure-metamodel](../design/reserved-structure-metamodel.md) |
| [update-notifications.svg](update-notifications.svg) | §14.5 Live Update Notifications |
| [example-metamodel-evolution.svg](example-metamodel-evolution.svg) | Appendix B.1 Worked Example — metamodel evolution |
| [example-commute-check.svg](example-commute-check.svg) | Appendix B.5 Worked Example — commute check |

## From the design notes

| Diagram | Source note |
|---------|-------------|
| [reserved-structure-metamodel.svg](reserved-structure-metamodel.svg) | [reserved-structure-metamodel](../design/reserved-structure-metamodel.md) — the reserved structure metamodel (`ProjectStructure` / `Folder` / `Model`) |
| [vellum-offline-client-architecture.svg](vellum-offline-client-architecture.svg) | [vellum-offline-client](../design/vellum-offline-client.md) §3 — the offline-client Workspace layer over the Core SDK |
