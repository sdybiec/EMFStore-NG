# Vellum Workbench — Drill-down: Conflict Detection & Merge Wizard (M6)

- **Status:** **Spec draft, implemented since.** M6 shipped: `ui/dialogs/{MergeWizard,MergeWizardPage}` over the
  kit's `MergeSession`, wired end to end through `SyncGateway.conflicts()`/`resolveWith()`, with
  `ui/services/{WorkbenchConflictResolution,ConflictPolicyService}` added after this note for policy-driven
  auto-resolution and `FeatureJoinDialog` for the join seam. Its **vocabulary is now reconciled** against the built code — see
  [Reconciled against the code](#reconciled-against-the-code) for the sketch-name → shipped-name map. The prose
  remains the pre-implementation design; where it and the code differ, the code is authoritative.
- **Parent:** [vellum-rcp-application.md](vellum-rcp-application.md) (§7.5, M6)
- **Grounded in:** `client/SynchronizationController.java`, `client/workspace/{ConflictSurface,ConflictInbox,
  MergePreview}.java`, `merge/{Merger,InteractiveMergePolicy,Decision,MergeChoice,MergeResult}.java`,
  `conflict/{Conflict,ConflictResult,Severity}.java`; see also
  [customizing-conflict-detection.md](customizing-conflict-detection.md).

The merge engine already exists; M6 is (a) a thin **client `MergeSession`** wrapping it for interactive use, and
(b) the **Merge Wizard** that reproduces the reference prototype (Keep‑All‑My/Their, per‑conflict Keep‑My/Their +
Details).

---

## 1. Where the wizard plugs in

`SynchronizationController.update()` returns an `UpdateResult` whose status is one of
`UP_TO_DATE · UPDATED · MERGED · CONFLICT`. On a **hard** conflict it returns `CONFLICT` and applies nothing. That
is the wizard's entry point.

```mermaid
flowchart TD
  U["Update action"] --> UP["SynchronizationController.update()"]
  UP --> R{UpdateResult.status}
  R -->|UP_TO_DATE / UPDATED| DONE["apply incoming · refresh editors"]
  R -->|CONFLICT| MS["MergeSession.begin()<br/>(ConflictSurface.inbox)"]
  MS --> HARD{hard decisions?}
  HARD -->|none, soft only| AUTO["auto-merge (PreferLocal)<br/>show soft warnings (non-blocking)"]
  HARD -->|yes| WIZ["Merge Wizard<br/>(one row per Decision)"]
  WIZ --> FIN{Finish / Cancel}
  FIN -->|Finish| APPLY["MergeSession.resolve(choices)<br/>→ apply mergedPending · rebase to HEAD"]
  FIN -->|Cancel| ABORT["abort — no mutation; conflict persists"]
```

## 2. SDK surface the wizard binds to (all existing except `MergeSession`)

| Type | Role for the wizard |
|---|---|
| `Conflict(local, incoming, Severity)` | one detected clash of two operations. |
| `Severity {NONE, SOFT, HARD}` | HARD → a blocking wizard row; SOFT → a non-blocking warning. |
| `ConflictResult` | `hasHardConflict()`, `softConflicts()`, `maxSeverity()`. |
| `Decision(localOperations, incomingOperations)` | a connected component of conflicting ops → **one wizard row**. |
| `MergeChoice {ACCEPT_LOCAL, ACCEPT_INCOMING}` | the two buttons: *Keep My* / *Keep Their*. |
| `ConflictSurface.inbox(cur, local, incoming) → ConflictInbox(decisions, softWarnings)` | the row list + soft warnings. |
| `ConflictSurface.render(decision, project) → String` | human description (ids resolved to names/values) — the *Conflict Description*. |
| `ConflictSurface.localBlastRadius(decision, local) → Set<Op>` | local ops dropped if *Keep Their* is chosen — the *Details* impact. |
| `ConflictSurface.preview(cur, local, incoming, policy) → MergePreview` | speculative merge on a copy (no mutation) — *Preview*. |
| `InteractiveMergePolicy(MergeChoicePrompt)` where `choose(Decision) → MergeChoice` (null ⇒ abort) | the seam the wizard **is**. |
| `Merger.merge(project, local, incoming, policy) → MergeResult{MERGED\|ABORTED, mergedPending}` | runs the merge. |

## 3. Client convenience — `MergeSession` (new, wraps the above)

So the wizard never re-derives incoming/pending or worries about decision identity. It builds the decision list
**once** and resolves against that same fixed list (index-stable), eliminating the two-pass mismatch.

```text
class MergeSession:                                  // repository-client, no UI
    project, pending (local), incoming, surface = new ConflictSurface(), merger = new Merger(detector)
    decisions: List<Decision>                        // fixed, built once
    softWarnings: List<String>

    static begin(controller, headVersion) -> MergeSession:
        incoming = controller.incomingChanges(base, head)     // server.getChanges(base → head)
        pending  = projectSpace.pendingOperations()
        inbox    = surface.inbox(project, pending, incoming)  // decisions + soft warnings
        return new MergeSession(decisions = inbox.decisions(), soft = inbox.softWarnings(), …)

    describe(i)      -> surface.render(decisions[i], project)          // Conflict Description
    impact(i)        -> surface.localBlastRadius(decisions[i], pending) // Details: local ops dropped if Keep Their
    preview(choices) -> surface.preview(project, pending, incoming, policyOf(choices)).mergedPending()

    resolve(choices: MergeChoice[]) -> MergeResult:                   // choices[i] ↔ decisions[i]
        prompt = decision -> choices[ indexOf(decisions, decision) ]  // index-stable, deterministic
        result = merger.merge(project, pending, incoming, new InteractiveMergePolicy(prompt))
        if result.MERGED:
            apply(result.mergedPending()) to project; rebase base → head   // local pending ← merged residue
        return result                                                 // ABORTED (any null choice) ⇒ no mutation

    // Keep-All shortcuts map to headless policies (no per-row choice needed)
    resolveAllMine()  -> merger.merge(project, pending, incoming, new PreferLocalPolicy())     ; apply/rebase
    resolveAllTheirs()-> merger.merge(project, pending, incoming, new PreferIncomingPolicy())  ; apply/rebase
```

> **Why index-stable:** detection is deterministic, so the decision list `begin()` shows is the list `resolve()`
> feeds the merger, in the same order — the prompt maps choice `i` to decision `i`. The wizard therefore collects
> all choices up front (matching the all-in-one prototype) rather than driving a modal per decision.

## 4. Wizard structure (maps 1:1 to the prototype)

```mermaid
classDiagram
  class MergeWizard {
    +conflicts: ConflictRowVM[*]
    +keepAllMine()
    +keepAllTheirs()
    +preview()
    +finish() ~resolve~
    +cancel() ~abort~
  }
  class ConflictRowVM {
    +modelElement: String
    +attribute: String
    +opponent: String
    +description: String
    +choice: MergeChoice?
    +detailsMine / detailsTheirs
    +impact: Set~Op~
  }
  class MergeSession {
    +decisions: Decision[*]
    +softWarnings: String[*]
    +describe(i) / impact(i) / preview(choices)
    +resolve(choices) MergeResult
  }
  MergeWizard "1" o-- "*" ConflictRowVM
  MergeWizard "1" --> "1" MergeSession
  ConflictRowVM ..> Decision : from
```

| Prototype element | Source |
|---|---|
| **ModelElement** column | local op `modelElementId()` → resolved element name |
| **Attribute** column | the conflicting feature name carried by the operation |
| **Opponent** column | the incoming op's author / opposing value |
| **Conflict Description** | `MergeSession.describe(i)` (= `ConflictSurface.render`) |
| **Keep My Change** | `MergeChoice.ACCEPT_LOCAL` |
| **Keep Their Change** | `MergeChoice.ACCEPT_INCOMING` |
| **Details** (per option) | decision's local/incoming ops + `impact(i)` cascade dropped when taking Theirs |
| **Keep All My / Their Changes** | `resolveAllMine()` / `resolveAllTheirs()` |
| **Finish** | `resolve(choices)` → apply + rebase (+ optional commit) |
| **Cancel** | abort — no mutation; conflict persists |

Header line ("Some of your N composite / M overall changes conflict with …") is computed from the change counts and
`ConflictResult`.

## 5. Wizard page/state flow

```mermaid
stateDiagram-v2
  [*] --> Listing
  Listing --> Listing: choose Keep My / Keep Their per row
  Listing --> AllMine: Keep All My
  Listing --> AllTheirs: Keep All Their
  Listing --> Previewing: Preview (all rows chosen)
  Previewing --> Listing: back
  Listing --> Resolved: Finish (all rows chosen)
  AllMine --> Resolved
  AllTheirs --> Resolved
  Resolved --> [*]: apply + rebase → refresh editors/history
  Listing --> Cancelled: Cancel
  Cancelled --> [*]: no mutation
```

- **Finish enabled** only when every hard row has a choice (or a Keep‑All was used).
- **Preview** runs `preview(choices)` on a copy and shows the resulting pending list — never mutates the project.

## 6. Hard vs soft, blast radius, re-entrancy

- **Hard** conflicts are blocking rows (must choose). **Soft** conflicts are auto‑merged (the inbox's speculative
  `PreferLocal`) and listed as **non‑blocking warnings** on a summary strip — matching the prototype, which only
  presents hard conflicts as choices.
- **Blast radius:** choosing *Keep Their* for a decision drops the local op **and its dependent local ops**
  (`localBlastRadius`); Details shows this so the user sees the true impact before committing.
- **Re-entrancy:** while a merge is unresolved, edits/commit on that project are blocked; the navigator badges the
  project as *in conflict*. Cancelling leaves the `CONFLICT` state — the user must Update again to retry.

## 7. Sequence — resolve and apply

```mermaid
sequenceDiagram
  actor U as User
  participant W as Merge Wizard
  participant M as MergeSession
  participant G as Merger + ConflictSurface
  participant PS as ProjectSpace
  U->>W: Update reported CONFLICT → open wizard
  W->>M: begin(controller, head)
  M->>G: inbox(project, pending, incoming)
  G-->>W: decisions[] + soft warnings
  loop each hard row
    U->>W: Keep My / Keep Their (Details…)
  end
  opt Preview
    W->>M: preview(choices)
    M->>G: merge on a copy (no mutation)
    G-->>W: merged pending (read-only)
  end
  U->>W: Finish
  W->>M: resolve(choices)
  M->>G: merge(project, pending, incoming, InteractiveMergePolicy(prompt))
  G-->>M: MergeResult(MERGED, mergedPending)
  M->>PS: apply mergedPending · rebase base → HEAD
  M-->>W: merged → close
  W-->>U: editors/history refresh — may now commit
```

## 8. Extensibility (already pluggable — the wizard rides on it)

- **Detection semantics:** `FineGrainedConflictStrategy` + a `FeatureConflictPolicy` (relax ordering / raise
  keyed‑uniqueness) per `customizing-conflict-detection.md`; the wizard renders whatever `Decision`s the detector
  yields — no wizard change.
- **Custom merge UI:** replace the wizard entirely; it is just a `MergeChoicePrompt` (or a `MergeSession` client).
- **Auto policies:** headless (`PreferLocal`/`PreferIncoming`/`AbortOnHardConflict`) reuse the same engine for
  scripted/dev flows — the Keep‑All buttons *are* these policies.

## 9. Edge cases

| Case | Handling |
|---|---|
| Only soft conflicts | no wizard; auto‑merge; show warnings; `UPDATED`. |
| Cancel mid‑resolve | prompt yields `null` for an unresolved row ⇒ `MergeResult.ABORTED`; nothing applied. |
| Concurrent HEAD moved again | on Finish, rebase targets the head captured at `begin()`; a newer head ⇒ re‑run Update (optimistic, same as commit). |
| Keep‑Their drops many local ops | Details lists the `localBlastRadius`; require an explicit confirm if it is large. |
| Merged residue still conflicts to commit | after apply+rebase the user commits normally; a stale base re‑enters the Update→merge loop. |

## 10. Testing (M6)

- **Unit (no UI):** `MergeSession` over scripted `MergeChoice[]` — mirror `InteractiveMergeTest`
  (`new InteractiveMergePolicy(decision -> ACCEPT_LOCAL/…)`); assert `mergedPending`, apply/rebase, and that a
  `null` choice aborts with no mutation.
- **Integration (`repository-integration-tests`):** two clients edit the same feature → real hard conflict →
  wizard choices (mixed / all‑mine / all‑theirs) → resolve → committing client succeeds; verify the other side's
  state per choice.
- **UI (SWTBot):** row rendering (element/attribute/opponent/description), Details = blast radius, Preview shows
  result without mutating, Finish gated on all‑chosen, Cancel leaves conflict.

## 11. Steps feeding M6

1. **`MergeSession`** in `repository-client` (wrap `ConflictSurface` + `Merger` + apply/rebase) **+ unit tests** —
   no UI, green in isolation.
2. Wizard **view-models** (`ConflictRowVM`, choice state, Keep‑All, header counts).
3. **Merge Wizard** pages (conflict list · Details · Preview · soft‑warning strip).
4. **Wire** `update() == CONFLICT` → open wizard → `resolve` → refresh editors/history + navigator badge.
5. **SWTBot + integration** for the mixed / all‑mine / all‑theirs / cancel matrices.

Steps 1 lands before any UI (mirrors the existing `InteractiveMergeTest`); steps 2–5 are pure RCP.


## Reconciled against the code

The Status line above records that this note is the **pre-implementation spec** and that the code is
authoritative where the two differ. This section is that reconciliation, done the cheap and durable way: rather
than rewrite a design document into a description of its own outcome, it maps the **sketch vocabulary below to
the built vocabulary**, so a reader who greps a name from this note lands on the type that actually exists.
Everything not listed was checked and matches.

| In this note | Built as |
|---|---|
| `AbortOnHardConflict` | `merge.AbortOnHardConflictPolicy` |
| `PreferLocal` / `PreferIncoming` | `merge.PreferLocalPolicy` / `merge.PreferIncomingPolicy` |
| `ConflictRowVM` | **no equivalent** — the wizard renders conflicts directly in `MergeWizardPage`; there is no per-row view-model type |

Verified unchanged: `MergeChoice.{ACCEPT_LOCAL,ACCEPT_INCOMING}`, `MergeResult`'s `ABORTED`/`MERGED`, and the
`ConflictSurface`/`ConflictInbox`/`MergePreview` trio. Added after this note: `WorkbenchConflictResolution` and
`ConflictPolicyService` (policy-driven auto-resolution) and `FeatureJoinDialog` (the join seam).
