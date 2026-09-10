# The conflict inbox

*For anyone building a merge UI on Vellum, and for anyone deciding which tier can offer one.*

When an update cannot merge cleanly, the client does not fail and it does not guess. It hands back an **inbox**:
the set of choices a human or a policy has to make before the merge can proceed. This note is about what is in
that inbox, the three ways to answer it, and which client tiers can offer which.

The Workbench's Merge Wizard has its own drill-down at
[vellum-rcp-merge-wizard.md](vellum-rcp-merge-wizard.md) — how it binds, its pages, its sequence. This is the
layer underneath, which is deliberately UI-free and shared.

---

## 1. What arrives when a merge aborts

Four types, in increasing size:

| | Is |
|---|---|
| `Conflict(local, incoming, Severity)` | One detected clash between two operations |
| `Severity {NONE, SOFT, HARD}` | Whether it blocks |
| `Decision(localOperations, incomingOperations)` | A **cluster** of mutually-conflicting operations — one choice |
| `ConflictInbox(decisions, softWarnings)` | Everything one sync needs answered |

The hard/soft split is the first thing to get right, because they are not two intensities of the same thing.

- **Hard** conflicts block. Each becomes one row that must be answered.
- **Soft** conflicts are **already auto-merged** by the time you see them — the inbox resolves them speculatively
  — and are surfaced as non-blocking warnings. They are things worth telling a user about, not things to ask them.

## 2. Why a decision is a cluster rather than a pair

The unit of choice is not "these two operations disagree". It is a **connected component** of conflicting
operations, and the reason is in the record's own description: *accepting one side requires rejecting the other*.

That has a consequence a merge UI has to show, and which is easy to leave out:

> Choosing *keep theirs* for a decision drops the local operation **and its dependent local operations**.

`ConflictSurface.localBlastRadius` computes that set, so an interface can show the true cost of a choice before
it is made rather than after. A UI that presents a two-button choice without it is offering a decision whose
consequences are hidden at exactly the moment they matter.

## 3. Three ways to answer an inbox

Everything downstream is one of these:

| Answer | Shape | Expresses |
|---|---|---|
| **A blanket policy** | `PreferLocal`, `PreferIncoming`, a time-based last-writer-wins, a per-feature policy | One rule for the whole merge |
| **A per-decision walk** | `InteractiveMergePolicy(prompt)`, where `choose(Decision) → MergeChoice` | A different side per collision |
| **Abort** | the prompt returns null | "Not now" — the workspace is untouched |

The middle one is the whole reason the inbox exists as a data structure rather than a policy argument:

> Per-conflict resolution is what no single headless policy expresses: one merge can keep the local side of one
> collision and take the incoming side of the next.

Abort being a *return value* rather than an exception is deliberate too. A user closing a merge dialog is not an
error; it leaves the project in its conflicted state, and the user updates again when ready.

## 4. `MergeSession` — the model a wizard renders

`MergeSession` turns an inbox into rows, holds each row's choice, and produces the prompt the merger consumes.
It is **SWT-free and headless-testable**, and that is not incidental tidiness — it is what lets the same model
back a wizard, a test, and a sample tour.

It offers what a merge UI actually needs: the rows, the soft warnings, `unresolvedCount()`, `isComplete()`,
per-row `resolve(...)`, and the two shortcuts every merge UI grows — keep all mine, keep all theirs.

One structural property is worth naming because it fixes a class of bug rather than an instance:

> The decision list is built **once** and resolved against that same fixed list, index-stable. The wizard never
> re-derives incoming or pending, and never has to worry about decision identity.

A UI that derives the decisions to display and then derives them again to apply the answers is one re-derivation
away from applying choice #2 to conflict #3. Building the list once removes the possibility rather than testing
for it.

Alongside it, `ConflictSurface.preview` runs a speculative merge **on a copy** — so "show me what this would do"
never mutates the workspace.

## 5. Where interactive resolution is refused

There is exactly one place, and it is worth knowing before designing around it. The pessimistic locked sync
rejects an `InteractiveMergePolicy` outright, because prompting a user would hold the **fleet-wide sync lock**
across human thinking time.

That is a real constraint on a UI design, not a limitation to work around: a locked sync must be answered by a
policy decided in advance, or not attempted. An interactive merge belongs on the optimistic path, where holding
nothing is the point.

## 6. Which tiers can offer which

This is where the picture is less uniform than it looks.

| Tier | Blanket policy | Per-decision walk |
|---|---|---|
| Java client kit / Workbench | yes | **yes** — `MergeSession` + `InteractiveMergePolicy` |
| Java sample tours | yes | yes — the golden-paths tour walks two independent collisions and chooses differently on each |
| Browser | yes — `conflicts()` then `resolve(policy)` | **no** |

The browser surfaces the inbox faithfully: `conflicts()` returns the decisions with their local and incoming
operations. What it does not have is a way to answer them **individually**. Its `resolve` takes a policy string
and applies it to the whole inbox, all the way down through the transpiled session, which is
`resolve(String policy)` there too. There is no per-decision entry point anywhere in the browser packages.

So a browser application can show a user their conflicts and let them pick one rule. It cannot let them keep
their own title and take the server's subtitle — which is the thing an interactive merge is *for*.

### A status claim that says otherwise

[tour-scene-browser-matrix.md](tour-scene-browser-matrix.md) marks the interactive-inbox scene as available in
the browser, citing the conflict parity harness as evidence. That harness drives an inbox of **exactly one
decision** and resolves it under a blanket policy — and with one decision, a blanket policy and a per-decision
choice are indistinguishable. The discriminating case is two decisions answered differently, which is precisely
what the Java scene does and what no browser exercise does.

The matrix's own opening says a scene can be undoable in a browser while every verb it needs is present, because
the scene needs them *composed*. This is that case, and the row says otherwise. Recorded here rather than
silently flipped, because the status column is documented as a judgement rather than something guarded — and a
judgement that a one-element sample supports a claim about per-element behaviour is the interesting part.

> **An inbox of one cannot demonstrate a per-element choice.** Any policy at all produces the same answer, so the
> test passes for every implementation, including the one that has no per-element capability.

## 7. If you are building one

1. **Take the inbox once.** Render from that list; resolve against that list.
2. **Show the blast radius** on each choice, not just the two operations.
3. **Treat soft warnings as information.** They are already merged; asking about them is asking a question with
   no answer.
4. **Make abort a first-class outcome.** It leaves the project conflicted, which is a valid place to be.
5. **Preview on a copy**, never on the workspace.
6. **Do not put an interactive prompt on the locked path** — it is refused, and for a good reason.
7. **If your tier only has a blanket policy, say so in the UI.** Offering a per-conflict interface backed by one
   rule is the substitution this codebase declines elsewhere.
