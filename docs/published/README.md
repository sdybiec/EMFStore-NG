# Published documents

Self-contained, one-page HTML documents that are **authored as HTML** and published as interactive artifacts on
claude.ai, committed here so they live with the repo rather than only in the artifact store.

Each file is standalone — CSS inlined, theme-aware (it follows the viewer's light/dark preference), no build step.
Open any file directly in a browser.

## How this differs from [`../design/rendered/`](../design/rendered/)

| | `design/rendered/` | **this folder** |
|---|---|---|
| Source of record | the Markdown note in `docs/design/` | **the HTML file here** — there is no Markdown source |
| Generated? | yes, regenerated when the note changes | no, hand-authored |
| Edit by | editing the `.md`, then re-rendering | editing the `.html` directly |

If you go looking for a `.md` behind one of these, there isn't one. Edit the HTML, then republish to the same
artifact URL so the committed copy and the published page stay in step.

### Checking a file against its published page

Every file here was verified byte-identical to its live artifact when committed. To re-check one, read the
artifact and compare the **authored** content — a published page is served wrapped in the platform's frame
runtime, so a whole-file diff will always differ. Strip everything up to and including the first `<body>`, and
the trailing `</body></html>`, then diff the remainder against the file here.

## Contents

### Positioning

| Document | File | Audience | Live artifact | Status |
|---|---|---|---|---|
| **Inside Vellum** — technical whitepaper: problem, principles, model layer, architecture and seams, correctness evidence, clients and deployment, operations, maturity | [inside-vellum.html](inside-vellum.html) | Architects, technical evaluators | [↗](https://claude.ai/code/artifact/7ced0b1b-0779-4e0f-9c08-5d259246f6a8) | **Draft** |
| **The Case for Vellum** — two-page executive summary; front matter to the whitepaper | [the-case-for-vellum.html](the-case-for-vellum.html) | Sponsors, decision-makers | [↗](https://claude.ai/code/artifact/de2ee09c-45ee-490f-8e4a-102c3ead4918) | **Draft** |

### Operations

| Document | File | Audience | Live artifact | Status |
|---|---|---|---|---|
| **Vellum Failure Impact Matrix** — component/failure impact analysis: 17 components across infra, logical and human axes, scored against Commit / Checkout / Auth / Realtime / Admin, with SPOF marks, blast radius, detection signal, countermeasure, game-day id and owner, plus the pairwise-failure view | [vellum-failure-impact-matrix.html](vellum-failure-impact-matrix.html) | Operators, resilience reviewers | [↗](https://claude.ai/code/artifact/af05452f-3f4b-4924-b936-12e0e5e4e761) | Living |

### Developer reference

| Document | File | Audience | Live artifact | Status |
|---|---|---|---|---|
| **Vellum Checkout Sequence** — what happens when a client checks a project out, and how it comes to know the model's metamodel mid-flight | [vellum-checkout-sequence.html](vellum-checkout-sequence.html) | Contributors | [↗](https://claude.ai/code/artifact/c7fffe80-7e22-4732-8a4e-b2ad137ceff5) | Living |
| **Eclipse Version Alignment** — the versions a developer has to reconcile across the Eclipse SimRel, Java, and the Tycho/target-platform stack | [eclipse-version-alignment.html](eclipse-version-alignment.html) | Contributors, RCP build | [↗](https://claude.ai/code/artifact/d9076c67-22b4-45df-b647-6e4976a28939) | Living |
| **The Stranded Context** — test postmortem: eleven SWTBot UI tests that passed alone and failed together, because a sibling unit test swapped the workbench's shared session state out from under views already watching it. The `WorkbenchContext` de-static-ing (ADR 0011 phase 2) is the fix; this is the reasoning behind it | [the-stranded-context.html](the-stranded-context.html) | Contributors | [↗](https://claude.ai/code/artifact/ba96cf8b-b21e-4f8e-a89a-381e7de795ea) | Living |
| **Where the Cache Goes** — seven places to put a cache in a read-only model follower, each with the data flow it changes and its measured cost. Leads with the measurement that reframes the question: large feature-map updates are expensive in *EMF's* representation, not in Vellum's replay, so the first decision is which representation the replica keeps — then re-runs every figure against an ordinary metamodel, where the ceiling rises ~40× and the recommendation collapses to one live projection. Companion to [`../design/read-only-model-followers.md`](../design/read-only-model-followers.md); the numbers come from `FeatureMapCostBenchmark`, `TypicalModelCostBenchmark`, `BufferedProjectionCeilingBenchmark` and `RepresentationMemoryBenchmark` | [where-the-cache-goes.html](where-the-cache-goes.html) | Architects, contributors | [↗](https://claude.ai/code/artifact/68929b44-d1ed-42a7-a91c-bc3781a1c7fc) | **Draft** |

### Prototypes

| Document | File | Audience | Live artifact | Status |
|---|---|---|---|---|
| **Operator Console (preview)** — an **interactive UI prototype** of the operator console: sign-in, node picker, drain, campaigns, tenant lifecycle, snapshot interval. Not a document and not the shipped console — the design reasoning is [`../design/admin-operator-ui.md`](../design/admin-operator-ui.md) and the real console is served by `AdminHttpServer` from `admin-ui.html` | [operator-console-preview.html](operator-console-preview.html) | Operators, UI review | [↗](https://claude.ai/code/artifact/f15c851a-6b5a-4327-a9d7-d53daf986091) | Preview |

## Published elsewhere

Two artifacts are **renderings of Markdown that already lives in the repo**. Nothing is at risk — the source of
record is the `.md`; these rows exist so the published page is discoverable from the repo and vice versa.

| Artifact | Source of record |
|---|---|
| [Authentication & Access Control ↗](https://claude.ai/code/artifact/072211a2-1171-4602-88ef-aebc117df46c) | [`../authentication-and-access-control.md`](../authentication-and-access-control.md) |
| [IMPLEMENTATION.md ↗](https://claude.ai/code/artifact/288d2c5e-08d1-4303-8593-e7e91704de06) | [`../../IMPLEMENTATION.md`](../../IMPLEMENTATION.md) |

Design notes rendered to HTML are tracked separately, in
[`../design/rendered/README.md`](../design/rendered/README.md).

## Superseded artifact URLs

Two documents were published twice. Link the current URL, not these:

| Superseded | Current |
|---|---|
| `313101d6-cd65-4118-bcc2-517b3871b5e4` (Vellum in Plain SWT) | [`ea2637ae-…` ↗](https://claude.ai/code/artifact/ea2637ae-0ba4-42cf-bec0-6f8de57775b6) — source [`../design/vellum-plain-swt.html`](../design/vellum-plain-swt.html) |
| `82ea78b2-08be-43e3-94e1-4afabf8661d2` (persistence & fleet coordination) | [`dc82d92e-…` ↗](https://claude.ai/code/artifact/dc82d92e-0fbb-40c0-838e-ca491ca4e519) — the one [`../design/rendered/README.md`](../design/rendered/README.md) registers |

## Review notes carried by the drafts

The whitepaper and the executive summary are **drafts**, and both carry their caveats in the documents themselves.
Two are editorial positions that should be confirmed before either is shown outside the organization:

1. **No absolute performance figures are published.** Both documents give a cost model and name the benchmark
   harnesses instead, on the grounds that throughput numbers without a fixed hardware/datastore/workload
   specification cannot be verified. This matches the stance [`../capacity.md`](../capacity.md) already takes.
2. **The maturity assessment** (whitepaper §9) is inferred from test evidence, not from deployment history. It
   labels the browser kit and the RCP workbench "verified, not yet proven in production". Correct it if field
   exposure says otherwise.

Component, test-class and benchmark counts were taken from the repository at drafting time and should be
refreshed before release.

## Related

- The Failure Impact Matrix pairs with [`../resilience.md`](../resilience.md),
  [`../chaos-and-replicas.md`](../chaos-and-replicas.md) and
  [`../backup-restore-dr.md`](../backup-restore-dr.md); its game-day identifiers are the ones wired into the
  chaos plan.
- The whitepaper's reading map (Appendix B) points into the specification, the ADRs and the operator guides.
