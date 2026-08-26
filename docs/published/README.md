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

## Contents

| Document | File | Audience | Live artifact | Status |
|---|---|---|---|---|
| **Inside Vellum** — technical whitepaper: problem, principles, model layer, architecture and seams, correctness evidence, clients and deployment, operations, maturity | [inside-vellum.html](inside-vellum.html) | Architects, technical evaluators | [↗](https://claude.ai/code/artifact/7ced0b1b-0779-4e0f-9c08-5d259246f6a8) | **Draft** |
| **The Case for Vellum** — two-page executive summary; front matter to the whitepaper | [the-case-for-vellum.html](the-case-for-vellum.html) | Sponsors, decision-makers | [↗](https://claude.ai/code/artifact/de2ee09c-45ee-490f-8e4a-102c3ead4918) | **Draft** |
| **Vellum Failure Impact Matrix** — component/failure impact analysis: 17 components across infra, logical and human axes, scored against Commit / Checkout / Auth / Realtime / Admin, with SPOF marks, blast radius, detection signal, countermeasure, game-day id and owner, plus the pairwise-failure view | [vellum-failure-impact-matrix.html](vellum-failure-impact-matrix.html) | Operators, resilience reviewers | [↗](https://claude.ai/code/artifact/af05452f-3f4b-4924-b936-12e0e5e4e761) | Living |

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
