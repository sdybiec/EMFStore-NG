# Rendered design notes

Self-contained, one-page HTML renderings of the [design notes](../) — the same
pages published as interactive artifacts on claude.ai, committed here so they
live with the repo. Each file is standalone: all CSS is inlined, Mermaid
diagrams are pre-rendered to inline SVG (so they display offline, no JavaScript),
and the pages are theme-aware (they follow the viewer's light/dark preference).
Open any file directly in a browser.

The Markdown notes in [`../`](../) remain the source of record; these renderings
are generated from them.

> ### ⚠️ Eight of these pages are behind their source
>
> **`customizing-conflict-detection`, `emfjson-binding-seam`,
> `persistence-and-fleet-coordination`, `reservation-conflict-detection`,
> `tier-a-client`, `tier-b-buildout`, `tier-bc-client`, `vellum-sdk`** were all
> corrected in the [audit sweep](../design-note-audit-ledger.md) without their
> renderings being regenerated. Read the Markdown for those eight. The live
> artifacts linked below are equally behind — they are published copies of these
> files.
>
> This paragraph used to end "and refreshed when a note changes." That was a
> **process claim with nothing behind it**: no generator is committed to this
> repo, so "generated from them" is not reproducible by anyone reading this, and
> nothing detects a note changing without its rendering following. The audit
> sweep then proved the point by invalidating eight pages in a row without
> noticing — the sweep's own rule is that a correction is only as wide as the
> search that follows it, and every one of those searches covered `*.md` only.
>
> **A second copy of a document is a second thing to keep true.** The options
> are to commit the generator and run it in CI, or to stop shipping a copy and
> link the Markdown. Deciding that is outstanding work, tracked in the ledger;
> until then this banner is the honest state.

Grouped by the same themes as the [design-notes index](../README.md).

| Theme | Rendered page | Source note | Live artifact |
|---|---|---|---|
| Index | [design-notes-index.html](design-notes-index.html) | [../README.md](../README.md) | [↗](https://claude.ai/code/artifact/36b94090-3424-475e-98b3-a5e3f40ef371) |
| Index | [rendered-map.html](rendered-map.html) | [README.md](README.md) | [↗](https://claude.ai/code/artifact/98fb7ef6-3c89-461a-bd84-68d923ffa0d1) |
| Client tiers | [tier-a-client.html](tier-a-client.html) | [tier-a-client.md](../tier-a-client.md) | [↗](https://claude.ai/code/artifact/33d36035-d187-439c-8ee2-f362b54a6a66) |
| Client tiers | [tier-bc-client.html](tier-bc-client.html) | [tier-bc-client.md](../tier-bc-client.md) | [↗](https://claude.ai/code/artifact/66015d44-518d-4833-857a-27e2562d2edc) |
| Client tiers | [tier-b-buildout.html](tier-b-buildout.html) | [tier-b-buildout.md](../tier-b-buildout.md) | [↗](https://claude.ai/code/artifact/601a7699-fff2-487a-a767-2c59b4ca560d) |
| Headless SDK | [vellum-sdk.html](vellum-sdk.html) | [vellum-sdk.md](../vellum-sdk.md) | [↗](https://claude.ai/code/artifact/77b39d8b-6894-4fd8-9569-05ea05518be5) |
| Headless SDK | [emfjson-binding-seam.html](emfjson-binding-seam.html) | [emfjson-binding-seam.md](../emfjson-binding-seam.md) | [↗](https://claude.ai/code/artifact/202a872d-a51b-4e88-a766-4e7200ee6f3e) |
| Headless SDK | [emf-extlibrary-sample-app.html](emf-extlibrary-sample-app.html) | [emf-extlibrary-sample-app.md](../emf-extlibrary-sample-app.md) | [↗](https://claude.ai/code/artifact/b7084629-ae53-4b12-bdea-96b03478834c) |
| Headless SDK | [vellum-sdk-golden-paths.html](vellum-sdk-golden-paths.html) | [vellum-sdk-golden-paths.md](../vellum-sdk-golden-paths.md) | [↗](https://claude.ai/code/artifact/974f2a47-f3d0-428b-8b13-60b704f31b26) |
| Headless SDK | [emf-goldenpaths-sample.html](emf-goldenpaths-sample.html) | [emf-goldenpaths-sample.md](../emf-goldenpaths-sample.md) | [↗](https://claude.ai/code/artifact/99edebfc-1743-48b5-aad6-e5cfc52f7e35) |
| Conflict &amp; merge | [customizing-conflict-detection.html](customizing-conflict-detection.html) | [customizing-conflict-detection.md](../customizing-conflict-detection.md) | [↗](https://claude.ai/code/artifact/b314a262-278e-4284-b9bc-0db7d4b98b9f) |
| Conflict &amp; merge | [reservation-conflict-detection.html](reservation-conflict-detection.html) | [reservation-conflict-detection.md](../reservation-conflict-detection.md) | [↗](https://claude.ai/code/artifact/a4c5f521-eb01-4064-a3fc-8dface3a8359) |
| Persistence | [persistence-and-fleet-coordination.html](persistence-and-fleet-coordination.html) | [persistence-and-fleet-coordination.md](../persistence-and-fleet-coordination.md) | [↗](https://claude.ai/code/artifact/dc82d92e-0fbb-40c0-838e-ca491ca4e519) |
| Modeling | [reserved-structure-metamodel.html](reserved-structure-metamodel.html) | [reserved-structure-metamodel.md](../reserved-structure-metamodel.md) | [↗](https://claude.ai/code/artifact/67819873-a151-4531-9d52-d6c2b611ee83) |
| Workbench (RCP) | [vellum-rcp-index.html](vellum-rcp-index.html) | [vellum-rcp-index.md](../vellum-rcp-index.md) | [↗](https://claude.ai/code/artifact/ab7d4c44-936b-4fd5-8fa2-dbd308b3a4f3) |
| Testing | [offline-torture-test-harness.html](offline-torture-test-harness.html) | [offline-torture-test-harness.md](../offline-torture-test-harness.md) | [↗](https://claude.ai/code/artifact/9f9b6f47-06c4-4bb4-8818-a0dd98327573) |
