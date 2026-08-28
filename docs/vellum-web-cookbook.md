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
| 5 | [React](#5--react) | how do I bind all that to components? |
| 6 | [Svelte](#6--svelte) | …in Svelte? |
| 7 | [Vue](#7--vue) | …in Vue? |
| 8 | [Test it, without a server](#8--test-it-without-a-server) | how do I test an offline feature in CI? |

## Starting from scratch

If you have no app yet, generate one rather than assembling it from the recipes below:

```sh
node vellum-create-app/bin/create-vellum-app.mjs my-notes --framework react   # or svelte, vue
cd my-notes && npm install && npm run dev
```

[`create-vellum-app`](../vellum-create-app/README.md) writes a small working app — connect, pick a project, edit
offline, commit — with the part that is genuinely awkward already wired: the classic Web Worker that runs the
J2CL-transpiled engine, and the Vite plugin that serves its bundles. Those files are byte-identical to the example
apps' and drift-guarded against them. The recipes below are then how you extend it.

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

## What you wire together

Before the recipes, the shape of the thing. Vellum gives you three objects on the main thread and runs the merge
engine in a Web Worker; you write the components, the provider, and the `Worker` itself. **Amber is yours, blue is
Vellum's.**

```mermaid
flowchart TB
  subgraph L1["Your app — you write and own this"]
    UI["Components<br/>editor · project list · status"]
    PROV["Provider / context<br/>VellumProvider · setVellumClient · provideVellumClient"]
    WK["The Worker<br/>new Worker('vellum-worker.js')"]
  end

  subgraph L2["The framework adapter"]
    BIND["@vellum/react · @vellum/svelte · @vellum/vue<br/>four bindings — workspace · projects · presence · versionEvents"]
  end

  subgraph L3["@vellum/client — main thread"]
    WF["WorkspaceFacade<br/>checkout · edit · update<br/>commitWithRebase · resolve"]
    ADM["WorkspaceAdmin<br/>list · usage · revert<br/>forget · reset"]
    VC["VellumClient<br/>login · projects · acl<br/>history · realtime"]
  end

  subgraph L4["Web Worker — one per open workspace"]
    HOST["WorkspaceHost<br/>stores + write lock"]
    ENG["Transpiled merge engine<br/>the same code the desktop runs"]
  end

  SRV[("Vellum server")]

  UI --> BIND
  PROV --> BIND
  BIND --> WF
  BIND --> VC
  ADM --> WF
  WK -. "you own its lifecycle" .-> HOST
  WF -. "Promise RPC" .-> HOST
  HOST --> ENG
  HOST -- "checkout · getChanges · commit" --> SRV
  VC -- "HTTP · SSE · WebSocket" --> SRV

  classDef mine fill:#fde9b8,stroke:#a8730a,stroke-width:2px,color:#3b2b00
  classDef given fill:#dce8fd,stroke:#2b56b8,color:#0d2450
  classDef remote fill:#e4e4e4,stroke:#555,color:#222
  class UI,PROV,WK mine
  class BIND,WF,VC,ADM,HOST,ENG given
  class SRV remote
  style L1 fill:#fffdf5,stroke:#d9c48a
  style L2 fill:#fafcff,stroke:#c3d3f0
  style L3 fill:#fafcff,stroke:#c3d3f0
  style L4 fill:#fafcff,stroke:#c3d3f0
```

*Figure: [vellum-web-integration-components.svg](diagrams/vellum-web-integration-components.svg) — the same picture, pre-rendered.*

Two boundaries in that picture are worth internalising early, because they explain most of the API's shape:

- **The worker boundary.** Every workspace verb is a Promise across a worker RPC, so `edit` / `commit` / `update` are
  all `async` — there is no synchronous read of the model. That is what keeps a large merge off the UI thread.
- **Two paths to the server.** `VellumClient` talks to it over HTTP/SSE/WebSocket for catalog, ACL, history and
  realtime; the worker talks to it *separately* for checkout, changes and commits. An app can be offline for the
  second while still online for the first, which is why connectivity is a signal rather than a mode.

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

Recipes 2 and 3 are two paths through one state machine. The whole local lifecycle is small enough to hold in your
head, and every transition is a verb you have now seen:

```mermaid
stateDiagram-v2
  direction TB

  [*] --> NotLocal
  NotLocal --> Clean: checkout()
  Clean --> Dirty: edit(ops)
  Dirty --> Clean: commitWithRebase(msg) → phase "commit"
  Dirty --> Conflicted: update("AbortOnHardConflict") → status "ABORTED"
  Conflicted --> Clean: resolve(policy)
  Dirty --> Clean: revert() — discard edits, keep the checkout
  Clean --> NotLocal: forget() — drops workspace + registry entry

  note right of NotLocal
    Nothing on this device yet.
    share() creates the project
    server-side and opens it here.
  end note

  note right of Dirty
    Edits are durable in the pending
    log the moment edit() resolves.
    hasPending() drives your
    "N unsynced edits" indicator.
  end note

  note right of Conflicted
    Nothing was applied — the
    workspace is untouched, so it is
    safe to show conflicts() and wait
    for the user to pick a side.
  end note
```

*Figure: [vellum-web-workspace-lifecycle.svg](diagrams/vellum-web-workspace-lifecycle.svg) — the workspace lifecycle, with the verb that drives each transition.*

The two states to design your UI around are **Dirty** (work exists only here — show it) and **Conflicted** (nothing
was applied — ask, do not guess).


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

Which is worth a picture of its own, because "local state" is four different stores with different
durability, and the destructive verbs hit different ones:

```mermaid
flowchart TB
  subgraph browser["The browser origin — none of this is shared with anyone else"]
    direction TB

    subgraph opfs["OPFS — durable, worker-only"]
      PL["Pending log<br/>your uncommitted edits<br/>survives a crash or a closed tab"]
    end

    subgraph idb["IndexedDB — durable, main thread"]
      SNAP["Snapshots<br/>one per checked-out project"]
      REG["Registry blob<br/>which projects are local"]
      SET["Settings + conflict policy"]
    end

    subgraph vol["Volatile — gone on reload"]
      SESS["Session id<br/>unless you persist it"]
      CACHE["Service-worker read cache"]
    end
  end

  SRV[("Vellum server<br/>the only shared truth")]

  PEND["hasPending() · pending() · usage()"] --> PL
  PROJ["project() · baseVersion()"] --> SNAP
  LIST["admin.list() · WorkspaceRegistry"] --> REG
  CONF["admin.settings · admin.conflictPolicy"] --> SET
  AUTH["client.session() · useSession()"] --> SESS
  CLR["admin.clearCaches()"] --> CACHE

  PL -- "commitWithRebase()" --> SRV
  SRV -- "checkout() · update()" --> SNAP

  classDef durable fill:#dff0e3,stroke:#137333,color:#0b3d1a
  classDef volatile fill:#fbe0dd,stroke:#b3261e,color:#4a0f0b
  classDef api fill:#dce8fd,stroke:#2b56b8,color:#0d2450
  classDef remote fill:#e4e4e4,stroke:#555,color:#222
  class PL,SNAP,REG,SET durable
  class SESS,CACHE volatile
  class PEND,PROJ,LIST,CONF,AUTH,CLR api
  class SRV remote
  style browser fill:#fcfcfc,stroke:#bbb
  style opfs fill:#f5fbf6,stroke:#9ccaa8
  style idb fill:#f5fbf6,stroke:#9ccaa8
  style vol fill:#fdf6f5,stroke:#e0b3ae
```

*Figure: [vellum-web-state-residency.svg](diagrams/vellum-web-state-residency.svg) — where each piece of local state lives, and which call reads it.*

The green boxes survive a reload and a crash; the red ones do not. The pending log is the one that matters most: an
edit is durable the moment `edit()` resolves, before any network call, which is the whole basis of the offline
guarantee.

Safety is tiered on purpose, and the tiers are worth learning before you wire a settings screen:

| Verb | Drops | Guard first with |
|---|---|---|
| `clearCaches` | derived, re-fetchable state only | — |
| `revert(id)` | local edits; **keeps** the checkout | `hasUnsyncedWork(id)` |
| `forget(id)` | the whole local workspace + its registry entry | `hasUnsyncedWork(id)` |
| `reset()` | every workspace, then the store — a factory reset | `hasAnyUnsyncedWork()` |

`usage()` reports snapshot and registry bytes plus the origin's `navigator.storage.estimate()`; per-project pending
bytes come from `usageOf(id)`, since each workspace's pending log lives in its own worker.

## The framework adapters

Recipes 5–7 are deliberately **the same task in three spellings**: render the working state, record an edit, show an
unsynced indicator, and push. The adapters are symmetric by design — one context provider plus four bindings
(`workspace`, `projects`, `presence`, `versionEvents`) — so reading one recipe teaches you all three.

What differs is only how each framework spells reactivity:

| | Provide the client | Bind a workspace | Read a value |
|---|---|---|---|
| React | `<VellumProvider client>` | `useWorkspace(facade)` | destructured plain values |
| Svelte | `setVellumClient(client)` | `workspaceStore(facade)` | `$workspace.hasPending` |
| Vue | `provideVellumClient(client)` | `useWorkspace(facade)` | `hasPending.value` (unwrapped in templates) |

Each binding owns the same contract: reactive reads (`project` / `pending` / `hasPending` / `baseVersion` / `busy` /
`error`) and the SDK verbs (`edit` / `update` / `commit` / `commitWithRebase` / `sync` / `refresh`), each of which
refreshes the reads when it settles. You never call `refresh` by hand except from a version-event handler after a
*remote* commit.

Each framework also has a **runnable example app** — the same SPA three times, so you can read a whole application
rather than a snippet: [React](../vellum-example-spa/README.md), [Svelte](../vellum-example-spa-svelte/README.md),
[Vue](../vellum-example-spa-vue/README.md). Each README opens with a table of what its framework forces to differ from
the React original, which is a shorter list than you might expect.

## 5 · React

`useWorkspace` returns plain values, so a component reads them directly. `busy` gates the controls while a verb is in
flight; `hasPending` drives the offline-first affordance.

<!-- recipe: react-editor -->
```tsx
export function DocumentEditor({ workspace }: { workspace: WorkspaceFacade }) {
  const { project, hasPending, pending, busy, error, edit, commitWithRebase } = useWorkspace(workspace);

  if (error) return <p role="alert">Could not reach the workspace.</p>;
  if (!project) return <p>Opening…</p>;

  return (
    <>
      <button disabled={busy} onClick={() => edit([{ op: "setAttribute", element: "doc", feature: "title", value: "renamed" }])}>
        Rename
      </button>

      {/* `hasPending` is the offline-first affordance: work is safe locally, it just has not been pushed yet. */}
      {hasPending && <span>{pending.length} unsynced edits</span>}

      <button disabled={busy || !hasPending} onClick={() => commitWithRebase("from the editor")}>
        Push
      </button>
    </>
  );
}
```

Provide the client once at the root with `<VellumProvider client={client}>`; `useProjects`, `usePresence` and
`useVersionEvents` all read it from context and throw a named error if used outside the provider.

## 6 · Svelte

Svelte's adapter is a **store**, so the recipe is store usage — which is exactly what a component's `$workspace`
auto-subscription compiles to. In a `.svelte` file you write `$workspace.hasPending` and the compiler writes the
subscription and teardown for you.

<!-- recipe: svelte-editor -->
```ts
const workspace = workspaceStore(facade);

// In a .svelte component this is `$workspace` — the compiler writes this subscription for you.
const stop = workspace.subscribe((state: WorkspaceState) => {
  if (state.error) return render("Could not reach the workspace.");
  if (!state.project) return render("Opening…");

  // `hasPending` is the offline-first affordance: work is safe locally, it just has not been pushed yet.
  render(state.hasPending ? `${state.pending.length} unsynced edits` : "All changes pushed");
});

const rename = () => workspace.edit([{ op: "setAttribute", element: "doc", feature: "title", value: "renamed" }]);
const push = () => workspace.commitWithRebase("from the editor");
```

The store is lazy: it reads the working state when the first subscriber arrives and stops when the last one leaves, so
an unmounted component costs nothing.

## 7 · Vue

Vue's adapter is a **composable** returning refs. This is the `<script setup>` half; refs unwrap in the template, so
`<span v-if="hasPending">{{ status }}</span>` needs no `.value`.

<!-- recipe: vue-editor -->
```ts
const { project, pending, hasPending, busy, error, edit, commitWithRebase } = useWorkspace(facade);

// Refs unwrap in the template, so `<span v-if="hasPending">{{ status }}</span>` just works.
const status = computed(() => {
  if (error.value) return "Could not reach the workspace.";
  if (!project.value) return "Opening…";
  // `hasPending` is the offline-first affordance: work is safe locally, it just has not been pushed yet.
  return hasPending.value ? `${pending.value.length} unsynced edits` : "All changes pushed";
});

const rename = () => edit([{ op: "setAttribute", element: "doc", feature: "title", value: "renamed" }]);
const push = () => commitWithRebase("from the editor");
```

`useWorkspace` accepts a `MaybeRefOrGetter`, so passing a ref that swaps to a different workspace re-binds the
composable rather than requiring you to tear it down.

## 8 · Test it, without a server

Every recipe above is a thing your app does; this is how you keep it working. `@vellum/testkit`'s
`openTestWorkspace` hands you a **real** `WorkspaceFacade`, over the real host, the real stores and the real worker
RPC protocol — substituting only the two things a unit test cannot have, the J2CL engine bundle and the network. So
there is no second implementation of the verbs to drift out of step with the first, and the scenarios that matter
most offline are reachable: a stale-base 409, an idempotency key de-duplicating a lost acknowledgement, and
uncommitted work surviving a reload.

<!-- recipe: test-workspace -->
```ts
// A real WorkspaceFacade over the real host and stores — only the engine and the network are in-memory.
const ws = await openTestWorkspace({ initial: project({ book: { title: "orig", pages: "100" } }) });

// Edit offline. `edit()` reads the current value so the change package carries a faithful `oldValue`.
await ws.facade.edit([edit(await ws.facade.project(), "book", "title", "my title")]);

// Someone else commits while we were offline — this is how a test creates an incoming change at all.
ws.server.commitAs(ws.projectId, [edit(ws.server.state(ws.projectId), "book", "pages", "200")]);

// Push. Our base is stale, so this rides a real 409 → reconcile → retry inside `commitWithRebase`.
const outcome = await ws.facade.commitWithRebase("my edit");

const committed = ws.server.state(ws.projectId);
const landed = {
  phase: outcome.phase, // "commit"
  title: attribute(committed, "book", "title"), // "my title" — ours survived the rebase
  pages: attribute(committed, "book", "pages"), // "200" — so did theirs
  stillPending: await ws.facade.hasPending(), // false
};

// Uncommitted work survives a reload, because the pending log and snapshot are the real ones.
await ws.facade.edit([edit(await ws.facade.project(), "book", "title", "not yet pushed")]);
const reloaded = await ws.reopen();
const recovered = attribute(await reloaded.facade.project(), "book", "title"); // "not yet pushed"
```

Reach for `mockFetch` instead when the HTTP shape is the subject, and `vellumServerFetch(server)` to serve the
online reads — login, the catalog, per-project head — out of the same in-memory server the workspace commits to, so
the list a component renders and the project it edits cannot disagree.

The contract those semantics are pinned by is published too, at `@vellum/testkit/contract`: run
`workspaceContract(name, open)` against your own workspace implementation if you build one. It is a contract that has
been watched failing — the testkit's drift test breaks its own engine in four realistic ways and asserts which check
catches each.

## Adding a recipe

Recipes live in the package they exercise, each in a `cookbook/` directory beside `src/`:

| Package | Source | Runs it |
|---|---|---|
| `vellum-client-web` | [`cookbook/cookbook.ts`](../vellum-client-web/cookbook/cookbook.ts) | [`test/cookbook.test.ts`](../vellum-client-web/test/cookbook.test.ts) |
| `vellum-react-web` | [`cookbook/cookbook.tsx`](../vellum-react-web/cookbook/cookbook.tsx) | [`test/cookbook.test.tsx`](../vellum-react-web/test/cookbook.test.tsx) |
| `vellum-svelte-web` | [`cookbook/cookbook.ts`](../vellum-svelte-web/cookbook/cookbook.ts) | [`test/cookbook.test.ts`](../vellum-svelte-web/test/cookbook.test.ts) |
| `vellum-vue-web` | [`cookbook/cookbook.ts`](../vellum-vue-web/cookbook/cookbook.ts) | [`test/cookbook.test.ts`](../vellum-vue-web/test/cookbook.test.ts) |
| `vellum-testkit-web` | [`cookbook/cookbook.ts`](../vellum-testkit-web/cookbook/cookbook.ts) | [`test/cookbook.test.ts`](../vellum-testkit-web/test/cookbook.test.ts) |

1. Write it in the right package's `cookbook/`, wrapped in `// #region <id>` … `// #endregion <id>`. Keep fixtures
   outside the region — the region is what a reader copies.
2. Add a test in that package that actually runs it.
3. Quote it here under `<!-- recipe: <id> -->` in a fenced `ts` or `tsx` block.
4. If the package is new, add its source path to `RECIPE_SOURCES` in `vellum-client-web/test/cookbook.test.ts`.

The **drift guard is repo-wide** and lives in `vellum-client-web`: it reads every source above and this document, and
checks them in both directions, so an un-quoted recipe and an orphaned block both fail. Each package still *runs* its
own recipes in its own suite — the two halves answer different questions, and only executing the code can tell you it
still works.

## See also

- [`@vellum/testkit`](../vellum-testkit-web/README.md) — the testing kit: an offline workspace with no worker,
  no engine bundle and no server, plus the conformance contract.
- [`create-vellum-app`](../vellum-create-app/README.md) — the starter template: a working React / Svelte / Vue app
  with the engine worker already wired.
- [Vellum Web SDK — reference](vellum-web-sdk-reference.md) — every surface, by API.
- [The Vellum cookbook](design/vellum-sdk-cookbook.md) — the same discipline for the Java/desktop SDK.
- [The offline client design note](design/vellum-offline-client.md) — how the engine, stores and seams fit together.
- [SPA offline torture harness](design/spa-offline-torture-test-harness.md) — what proves the engine correct.
