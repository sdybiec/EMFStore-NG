# `@vellum/testkit` — the testing kit

Test an offline-first Vellum app without a Web Worker, a J2CL engine bundle, or a server.

```ts
import { openTestWorkspace, project, edit, attribute } from "@vellum/testkit";

const ws = await openTestWorkspace({ initial: project({ book: { title: "orig" } }) });

await ws.facade.edit([edit(await ws.facade.project(), "book", "title", "edited")]);
await ws.facade.commitWithRebase("my edit");

expect(attribute(ws.server.state(ws.projectId), "book", "title")).toBe("edited");
```

## What is real, and what is not

The temptation with a kit like this is to ship a hand-written `FakeFacade` — an object with the right method names
that returns plausible values. That is a second implementation of the workspace verbs, and it starts lying the day
the first one changes.

So `openTestWorkspace` does not do that. It builds the **real** `WorkspaceFacade`, over the **real** `WorkspaceHost`,
over the **real** `MemoryWorkspaceStore` and `MemoryPendingLogStore`, over the **real** worker RPC protocol. Two
things are substituted, and they are exactly the two a unit test cannot have:

| Substituted | Why | What is lost |
| --- | --- | --- |
| The J2CL engine bundle | It is a Maven build artifact loaded by a classic Web Worker. | The **merge algebra** — no operation normalization, no reference reconciliation, no delete handling. |
| The network | There is no server in a vitest process. | Nothing about the client; `MemoryVellumServer` implements the same `SyncEndpoint`. |

Everything between those two is production code, which is why the behaviours that matter most offline are the real
ones rather than approximations of them: the durable pending log, the base snapshot, the write lock, the commit
token, and `checkout`-recover.

**The merge algebra is not tested here, and this kit is not where to test it.** Vellum proves it against the Java
goldens in `vellum-engine-mergecore/parity` (19 fixtures through four runtime layers) and in real Chromium against a
live server in the [WA/WB/WC torture tiers](../docs/design/spa-offline-torture-test-harness.md). A second
implementation of it here would be a thing to keep in step, not a proof.

## The three scenarios worth having a kit for

Each of these is reachable in a few lines, and effectively unreachable with a hand-rolled fake:

```ts
// 1. Someone else committed while you were offline — the entry point to every conflict and auto-update test.
ws.server.commitAs(ws.projectId, [edit(ws.server.state(ws.projectId), "book", "pages", "200")]);
await ws.facade.commitWithRebase("mine");    // rides a real 409 → reconcile → retry

// 2. A reload. Uncommitted work survives, because the pending log and snapshot are the real ones.
await ws.facade.edit([...]);
const reloaded = await ws.reopen();          // fresh host + facade, same durable storage
expect(await reloaded.facade.hasPending()).toBe(true);

// 3. A lost acknowledgement. The server de-duplicates on the idempotency key, so a retry cannot double-apply.
```

## The online surface

```ts
const server = new MemoryVellumServer();
server.seed("alpha", { book: { title: "a" } });
const client = VellumClient.open("https://vellum.example", { fetch: vellumServerFetch(server).fetch });
```

`vellumServerFetch` answers login, the catalog, per-project head, branches and content type **out of the same server
the workspace commits to**, so the list a component renders and the project it edits cannot disagree. It is not the
whole REST surface; an unrouted path returns a 404 naming the method and path, which is a legible failure rather than
an empty object that makes a test pass for the wrong reason. Use `mockFetch` when the HTTP shape itself is the
subject.

## The conformance contract

`@vellum/testkit/contract` publishes what a browser workspace must do, as a suite you can run against any
implementation:

```ts
import { workspaceContract } from "@vellum/testkit/contract";
workspaceContract("my workspace", async () => ({ facade, commitAsAnotherClient, serverState, reopen }));
```

16 checks covering the verb surface and its state transitions — checkout, edit, commit, `NOTHING_TO_COMMIT`, update,
`previewUpdate`'s non-mutation, `commitWithRebase` from a stale base, the conflict inbox, `resolve`, `revert`,
`usage`, and recovery across a reload. The checks are plain async functions (`WORKSPACE_CONTRACT`), so a runner that
is not vitest can use them too.

A subject without `reopen()` **fails** the recovery checks rather than skipping them: a silent skip would let an
implementation claim conformance for behaviour it never implemented.

### It has been watched failing

A contract every implementation passes proves nothing until you have seen it fail one that deserves to. `test/drift.test.ts`
breaks the testkit's own engine in four realistic ways — each correct about everything else — and asserts *which*
check catches each, and what the message says:

| Injected fault | Caught by |
| --- | --- |
| `recordAll` keeps nothing | the edit check, on the working state |
| `previewIncoming` reconciles for real | the preview check, on "must not touch the state" |
| an abort reports an empty inbox | the conflict check, on "at least one conflict cluster" |
| `changePackageJson` commits an empty package | the commit check, **on the server's state** — the client looks fine |

The last one is the reason the contract carries `serverState()` at all. An offline client whose UI goes clean while
nothing left the device is the worst failure shape there is, and only an assertion on the server catches it.

## Running it

```sh
npm install && npm test     # 32 tests: 16 contract + 6 drift + 9 doubles + 1 cookbook recipe
npm run build               # dist/, for consumers
```
