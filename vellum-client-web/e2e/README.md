# Real-browser + live-server exercise

The one thing the Node parity harnesses can't verify: the J2CL-transpiled offline engine running in a **real browser
JS engine**, over **real browser storage** (an OPFS sync-access pending log + an IndexedDB snapshot store), driving the
full loop against a **real Vellum server** — including a commit the server actually accepts. This is the end-to-end proof
that closes ADR 0015 phase 2.

`run-live-loop.mjs`:

1. builds the browser assets (the merge-core bundle is a Maven prerequisite; the worker + `live-loop.browser.ts` are
   esbuilt to classic IIFE here — the worker `importScripts()`es the goog bundles, so it must be a classic worker);
2. launches the standalone `vellum-server` on a loopback port;
3. serves the assets and reverse-proxies the JSON API from **one origin**, so the browser is same-origin (no CORS);
4. drives real Chromium through `live-loop.browser.ts`: `login` over `fetch` + **`RepositoryEndpoint.share`** to create
   the project (main thread, so the browser stores stay clean), then the typed `WorkspaceFacade` over a `WorkspaceHost`
   in a real Web Worker (`connectMergeCoreWorker`) over the real `OpfsPendingLogStore` + `IndexedDbWorkspaceStore` +
   `fetch` `RepositoryEndpoint` — **`checkout` from the live server** (materialize its state; the engine is *not* handed
   the base) → `edit` → **commit to the live server** → `update`, then a worker restart where `checkout` **recovers**
   the local workspace;
5. asserts 10 checks: `share` created the project; `checkout` materialized the shared version + the server's state; the
   commit is accepted and advances the server head; `update` is up-to-date; and an *uncommitted* edit survives the
   worker restart over the same OPFS + IndexedDB (checkout-recover, no clobber), with the base version persisted.

## Run

```bash
# prerequisites (once):
mvn -pl repository-dist -am package                                   # the standalone server dist
mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package        # the transpiled merge-core bundle
cd vellum-client-web/e2e && npm install                               # playwright + esbuild (reuses a pre-installed Chromium)

npm test        # → "real-browser live-server exercise: 10/10 checks pass ✓"
```

The harness **skips** (exit 2, not a failure) if the server dist, the transpiled bundle, or a JDK is absent, printing
the command that produces each. It is opt-in — not wired into the default `vitest` suite, which has no browser or JDK.

## What it caught

Standing up the real loop surfaced two bugs the in-memory Node harnesses could not, now fixed in `@vellum/client`:

- **`VellumTransport` unbound `fetch`** — the global `fetch` was called as a bare method reference, which a
  `WorkerGlobalScope` rejects with *"Illegal invocation"* (a `window` tolerates it). Now bound to `globalThis`.
- **`defaultWorkerEnv` missing `CLOSURE_EVAL_PREFILTER`** — the goog bootstrap evals its bundled modules through that
  hook, so it must be set on the worker global before `importScripts`. Now set alongside the debug-loader defines.
