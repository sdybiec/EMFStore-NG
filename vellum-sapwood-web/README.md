# @vellum/sapwood (unpublished)

A [Sapwood](https://github.com/sdybiec/Sapwood) live model synced through a Vellum workspace: the app edits an Ecore
model in the browser through Sapwood's API, and Vellum records, merges and stores those edits as it does a desktop
EMF model's. This is phase 5 of [ADR 0022](../docs/adr/0022-sapwood-as-the-browsers-live-model.md), built ahead of its
preconditions and **not published**.

**Why unpublished.** ADR 0022 publishes this package once Sapwood is published (it is `0.0.0`, on no registry) and
after Vellum 1.0.0 (§3.7). Neither holds yet. (A third precondition, who owns sync for a Vellum-backed app, is settled:
Sapwood's ADR 0049 says Vellum does; ADR 0022 §11i.) Until they hold, the package is `private`, in no workflow and in
no release, like the spike it grew from, and it reaches Sapwood by path: a checkout beside this repository, built, or
`SAPWOOD_DIR`. It needs Sapwood `3ec1765` or later. When they hold, publishing is the step left: the package, a
`@sapwood/core` dependency in place of the path, and the guide moved to the docs site.

## What is here

| | |
| --- | --- |
| `src/binding.ts` | `SapwoodBinding`: open a resource from a workspace, then `record`, `update`, `commit`, `sync`, `reload`. |
| `src/recorder.ts` | Sapwood notifications as Vellum operations, held to the desktop's recorder by the spike's parity gate. |
| `src/writeback.ts` | The resource brought to what the workspace holds: by the elements an update names, or whole. |
| `src/model.ts` | A Sapwood resource as Vellum's element list. |
| [`GUIDE.md`](GUIDE.md) | How an app uses it, and what it does not do. |
| `example/` | Two librarians editing one library, one of them offline; `npm run example` runs and prints it. |
| `test/` | The binding against the real engine and a server that refuses anything its metamodel rejects. |

The spike (`../vellum-sapwood-spike`) keeps the gates that proved this code — phase 1's cases, the parity gate, the
write-back and convergence gates, the measurements — and runs them against this package's sources.

## Running it

```sh
# Sapwood beside this repository, built (or SAPWOOD_DIR pointing at one):
git clone https://github.com/sdybiec/Sapwood ../../sapwood && (cd ../../sapwood && npm ci && npm run build)
# This repository provisioned as CLAUDE.md says: the engine bundle and the client and testkit dists, fresh.
npm install
npm run typecheck
npx vitest run        # no `test` script, as in the spike: a package no workflow runs declares no gate entry point
npm run example
```
