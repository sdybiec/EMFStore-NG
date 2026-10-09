# Architecture Decision Records

Short, numbered records of significant, hard-to-reverse decisions — one decision per file, in the form
*context → decision → options considered → consequences*. They complement the [design notes](../design/README.md):
a design note explains how a part is built and stays in step with the code; an ADR captures a crossroads and why
one road was taken, and is **immutable once accepted** (supersede it with a new ADR rather than editing history).

| ADR | Title | Status |
|-----|-------|--------|
| [0001](0001-repository-module-split.md) | Split the Vellum monolith into `core` / `client` / `server` modules | Implemented |
| [0002](0002-model-level-access-control.md) | Model-level access control over the project directory hierarchy | Proposed |
| [0003](0003-local-credential-store.md) | Local username/password credential store (`local` auth provider) | Accepted (implemented) |
| [0004](0004-offline-client-kit.md) | Extract the offline client-kit (`repository-clientkit`) for non-RCP clients | Implemented |
| [0005](0005-client-kit-emf-layer.md) | Extract the opt-in client-kit EMF layer (`repository-clientkit-emf`) for non-RCP EMF clients | Implemented |
| [0006](0006-offline-first-client-architecture.md) | Offline-first runtime architecture for the Vellum Workbench (connectivity monitor, client session state machine, sync engine, sync-status badges) | Accepted — implemented (all six roadmap phases, plus the speculative-shadow transport and its display) |
| [0007](0007-multi-factor-authentication.md) | Multi-factor authentication (MFA) options — delegate for external providers, TOTP for `local` | Proposed (options sketch) |
| [0008](0008-framework-neutral-model-mapper-seam.md) | Framework-neutral model core and the `ModelMapper` seam (+ persist a metamodel id per project) | Accepted |
| [0009](0009-non-emf-mapper-targets-and-the-live-edit-crdt-boundary.md) | Non-EMF mapper targets (JSON-LD / JSON) and the live-edit / CRDT boundary | Accepted |
| [0010](0010-adding-eclipse-features-without-split-packages.md) | Adding Eclipse platform features to the Workbench without split packages | Accepted — all four phases built |
| [0011](0011-headless-vellum-sdk.md) | A headless, offline, metamodel-agnostic Vellum SDK (package the existing client tiers behind one façade) | Accepted |
| [0012](0012-emfjson-shape-and-rubric-json-metamodel.md) | An EMF-free JSON metamodel family — the emfjson instance shape (value-inspection) and Rubric, Vellum's JSON metamodel grammar (declarative) | Accepted |
| [0013](0013-enforcing-the-rubric-grammar.md) | Enforcing the Rubric grammar — a reusable validator invoked per seam, with a repair-at-merge / reject-pre-share posture | Accepted (implemented) |
| [0014](0014-metamodel-neutral-model-content-type.md) | A metamodel-neutral model content-type and the `ContentTypeHandler` seam (generalize the per-project nsURI id; carry Cambium package/version) | Accepted — implemented, all phases (share+checkout family-neutral; Cambium upgrade-on-checkout, schema-derived editor routing, a JSON-family handler) |
| [0015](0015-vellum-in-the-browser-offline-first-spas.md) | Vellum in the browser — an offline-first client tier for single-page apps (server browser-readiness, an online baseline, then the transpiled offline-first engine gated by the TCK) | Accepted — implemented (phases 0–5; the transpiled engine + parity gate green and proven in real Chromium; only the desktop code-signing certificates remain) |
| [0016](0016-workspace-admin-facade.md) | A unified `WorkspaceAdmin` facade for managing local client state (inspect / reset / bound / session / config) across the Java and web kits, closing the web kit's revert, policy-store, whole-store-reset, connectivity, and credential gaps | Accepted — steps 1–5 implemented, step 6 written (web revert + atomic forget/forgetAll; reset + usage; persisted settings + conflict-policy stores; connectivity + opt-in session persistence; cache bounds/eviction both kits; the [Java↔web parity checklist](../design/workspace-admin-parity.md)) |
| [0017](0017-snapshots-without-a-resident-project.md) | Snapshots without a resident project — a lazy, blob-backed `Project` (base blob + offset index + overlay), a copy-forward encode that reuses unchanged elements' bytes, and a digest that streams over the index | Accepted — phases 1, 2, 3, 5, 6, 7, 8, 9 built (span index holding no ids, blob-backed `Project` + contract, streaming digest, copy-forward encode, lazy `resolve`, a snapshot cadence bounded by work with an eager/lazy switch, a `has_snapshot` column so the walk need not decode to find a snapshot, an index walk that skips what it drops instead of allocating 1.02× a full decode, and an encode that reads the project instead of deep-copying it first); phase 4 dropped, and phase 7's end-to-end verification half closed — the mechanism measured end to end in §10, the embedder's own figure still owed; §9 records the thirteen things the building changed, including a resolve that could loop until the heap gave out and the ~3.5 MB per encode that was never in the writes |
| [0018](0018-containment-keyed-per-owning-type.md) | Keying containment and fragmentation per owning type, not per feature name — stop a library's name-keyed policy from constraining a downstream metamodel's feature names | Accepted — all four phases built |
