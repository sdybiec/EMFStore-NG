# The Vellum web cookbook — offline-first recipes

**Status:** built, and guarded. One executed recipe per task an SPA developer actually has to perform, for the browser
SDK. Every code block below is quoted **verbatim from compiled, executed source** —
[`cookbook/cookbook.ts`](../vellum-client-web/cookbook/cookbook.ts) in `vellum-client-web` — and
[`test/cookbook.test.ts`](../vellum-client-web/test/cookbook.test.ts) both runs every recipe and asserts these blocks
have not drifted from it. Prose and code cannot diverge: change a recipe and the drift guard fails, naming the recipe,
until this page is re-quoted.

This is the task-shaped companion to [the web SDK reference](vellum-web-sdk-reference.md), which is organized by API
surface. Start here; go there for the full signature of anything you meet.

| # | Recipe | Answers |
|---|---|---|
| 1 | [Connect and read the catalog](#1--connect-and-read-the-catalog) | how do I reach a Vellum server from the browser? |
| 2 | [Edit offline, push when you reconnect](#2--edit-offline-push-when-you-reconnect) | what does offline-first actually look like in code? |
| 3 | [Resolve a conflict](#3--resolve-a-conflict) | two people edited the same thing — now what? |
| 4 | [Manage local client state](#4--manage-local-client-state) | what is on this device, what does it cost, how do I clear it safely? |

## What these recipes run against

The code in each block is what your app writes: the real `VellumClient`, `WorkspaceFacade` and `WorkspaceAdmin`, over
the real transport, host, stores and worker RPC. Two things at the edges are stand-ins so the recipes can run in an
ordinary `vitest` process:

- the **server** is a scripted `SyncEndpoint` / `fetch` rather than a live Vellum server, and
- the **merge algebra** is an orchestration-level fake rather than the J2CL-transpiled engine.

Everything between those ends is production code. That split is deliberate — the transpiled engine against a live
server is already covered, in real Chromium, by the
[WA/WB/WC torture tiers](design/spa-offline-torture-test-harness.md); these recipes exist to keep the *documented shape
of the API* honest, which is the thing that rots.

Each recipe receives its workspace as an argument. The fixture that assembles one — stores, host, loopback RPC — sits
just outside the quoted regions in the source, the way a browser app would instead pass a `Worker` and a
`RepositoryEndpoint`. The app-facing half, `workspaceFacade(client)`, is identical either way.

## 1 · Connect and read the catalog

Open a client, check the server is up, sign in, list what you can see. `fetch` is injectable — which is how these
recipes run outside a browser, and how you stub the server in your own tests.

<!-- recipe: connect -->
```ts
const client = VellumClient.open(baseUrl, { fetch: fetchImpl });

const { ready } = await client.readyz();
if (!ready) throw new Error("server is not ready");

await client.login("ada", "secret");         // stores the session; every later call carries it
const projectIds = await client.projects.listProjects();

return projectIds;
```

The session is stored on the client, so every later call carries it. To survive a page reload, persist the id and hand
it back with `client.useSession(id)` — see the reference's
[connectivity & session persistence](vellum-web-sdk-reference.md#connectivity--session-persistence--now) section.

## 2 · Edit offline, push when you reconnect

The core loop. `checkout` materializes the server's state into a local workspace once; after that, edits go into a
**durable pending log** and the app keeps working with no network at all. Nothing is sent until you push.

<!-- recipe: offline-edit -->
```ts
await ws.checkout();                        // materialize the server's state locally (or recover an existing copy)

// …the network goes away. Edits are recorded into the durable pending log, not sent.
await ws.edit([{ op: "setAttribute", element: "doc", feature: "title", value: "written on a train" }]);
await ws.edit([{ op: "setAttribute", element: "doc", feature: "subtitle", value: "offline-first" }]);

const pendingWhileOffline = (await ws.pending()).length;
const dirty = await ws.hasPending();        // drive a "N unsynced edits" indicator from this

// …the network comes back. Commit-first: push, and rebase only if our base went stale.
const pushed = await ws.commitWithRebase("offline edits");
if (pushed.phase !== "commit") throw new Error("a hard conflict needs resolving — see recipe 3");

return { pendingWhileOffline: dirty ? pendingWhileOffline : 0, version: pushed.version };
```

**Reach for `commitWithRebase`, not `sync`.** Both push, but `commitWithRebase` commits *first* and reconciles only if
the base turned out stale. That ordering is what makes it safe to retry after an uncertain commit — if the ack was lost
mid-flight, the durable idempotency token de-dupes your own already-committed change, where an update-first path could
double-apply a non-idempotent operation. `sync` (update-then-commit) is the right verb when your intent is genuinely
"catch up, then commit".

`hasPending()` and `pending()` are cheap reads: drive an "N unsynced edits" indicator straight off them.

## 3 · Resolve a conflict

Under `AbortOnHardConflict` the engine refuses to guess. Nothing is applied, and the clashing pairs are parked in an
inbox for the app to render — then re-merged under a policy the user chose.

<!-- recipe: resolve-conflict -->
```ts
const outcome = await ws.update("AbortOnHardConflict");

if (outcome.status !== "ABORTED") return { parked: 0, status: outcome.status };

// Nothing was applied. The clashing pairs are parked, so the UI can show them side by side.
const inbox = await ws.conflicts();
for (const { local, incoming } of inbox) {
  console.log("conflict", { mine: local, theirs: incoming });
}

// The user picks a side; re-merge the inbox under that policy.
const resolved = await ws.resolve("PreferIncoming");

return { parked: inbox.length, status: resolved.status };
```

`ABORTED` means exactly that: the workspace is untouched, so it is safe to show the inbox and wait. `resolve` re-merges
the parked pairs under `PreferLocal` or `PreferIncoming` and rebases on a clean merge. To show a user what an update
*would* do before committing to it, `previewUpdate` runs the same reconcile as a dry run.

## 4 · Manage local client state

`WorkspaceAdmin` is the single object for everything on the device: what is checked out, what it costs, and the tiered
ways to get rid of it.

<!-- recipe: local-state -->
```ts
const open = await admin.list();             // which projects are checked out locally
const report = await admin.usage();          // snapshot + registry bytes, and the origin's storage estimate

// Safe: drops only re-fetchable derived state.
await admin.clearCaches();

// Destructive verbs are guarded — never discard work the server has not seen.
let discarded = false;
if (!(await admin.hasUnsyncedWork(projectId))) {
  await admin.revert(projectId);             // undo local edits, keep the checkout
  discarded = true;
}

return { open: open.length, snapshotBytes: report.snapshotBytes, discarded };
```

Safety is tiered on purpose, and the tiers are worth learning before you wire a settings screen:

| Verb | Drops | Guard first with |
|---|---|---|
| `clearCaches` | derived, re-fetchable state only | — |
| `revert(id)` | local edits; **keeps** the checkout | `hasUnsyncedWork(id)` |
| `forget(id)` | the whole local workspace + its registry entry | `hasUnsyncedWork(id)` |
| `reset()` | every workspace, then the store — a factory reset | `hasAnyUnsyncedWork()` |

`usage()` reports snapshot and registry bytes plus the origin's `navigator.storage.estimate()`; per-project pending
bytes come from `usageOf(id)`, since each workspace's pending log lives in its own worker.

## Adding a recipe

1. Write it in [`cookbook/cookbook.ts`](../vellum-client-web/cookbook/cookbook.ts), wrapped in
   `// #region <id>` … `// #endregion <id>`. Keep fixtures outside the region — the region is what a reader copies.
2. Add a test in [`test/cookbook.test.ts`](../vellum-client-web/test/cookbook.test.ts) that actually runs it.
3. Quote it here under `<!-- recipe: <id> -->` in a ```` ```ts ```` block.

The guard checks both directions, so an un-quoted recipe and an orphaned block both fail. Run
`npx vitest run test/cookbook.test.ts` in `vellum-client-web`.

## See also

- [Vellum Web SDK — reference](vellum-web-sdk-reference.md) — every surface, by API.
- [The Vellum cookbook](design/vellum-sdk-cookbook.md) — the same discipline for the Java/desktop SDK.
- [The offline client design note](design/vellum-offline-client.md) — how the engine, stores and seams fit together.
- [SPA offline torture harness](design/spa-offline-torture-test-harness.md) — what proves the engine correct.
