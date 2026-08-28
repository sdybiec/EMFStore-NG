/**
 * The web cookbook's recipes — compiled, executed source. Each `#region id` … `#endregion id` below is quoted verbatim
 * into `docs/vellum-web-cookbook.md`, and `test/cookbook.test.ts` both runs every recipe and asserts the doc's blocks
 * have not drifted from these regions. Prose and code therefore cannot diverge: change a recipe and the drift guard
 * fails until the doc is re-quoted. This mirrors the Java tier's `Cookbook.java` / `CookbookTest` pair.
 *
 * <h2>What is real here, and what is a stand-in</h2>
 *
 * The code *inside* each region is what an app writes — the real `VellumClient`, `WorkspaceFacade` and
 * `WorkspaceAdmin`, calling the real transport, host, stores and RPC. What each recipe receives as an argument is a
 * test fixture, assembled by {@link openLocalWorkspace} and the callers in the test:
 *
 * - the **server** is a `SyncEndpoint` / `fetch` stand-in rather than a live Vellum server, and
 * - the **merge algebra** is `FakeBundle` rather than the J2CL-transpiled engine.
 *
 * Everything between those two ends is production code. The transpiled engine against a live server is covered by a
 * different tier — the WA/WB/WC harnesses in `torture/` and `e2e/` — so these recipes deliberately do not duplicate it;
 * they exist to keep the *documented shape of the API* honest.
 */
import { VellumClient } from "../src/client.js";
import type { FetchLike } from "../src/transport.js";
import { WorkspaceAdmin } from "../src/admin/workspace-admin.js";
import { MemoryPendingLogStore } from "../src/pending/store.js";
import { loopback } from "../src/runtime/protocol.js";
import { serveEngine } from "../src/runtime/host.js";
import { WorkspaceClient } from "../src/runtime/client.js";
import { workspaceFacade, type WorkspaceFacade } from "../src/runtime/facade.js";
import { WorkspaceHost, createWorkspaceHostEngine, type SyncEndpoint } from "../src/runtime/workspace-host.js";
import { WorkspaceRegistry } from "../src/workspace/registry.js";
import { MemoryWorkspaceStore, type WorkspaceStore } from "../src/workspace/store.js";
import { FakeBundle } from "../test/fake-engine.js";

// ---- recipe 1 · connect ----------------------------------------------------------------------------------------

/**
 * Opens a client against a Vellum server, signs in, and reads the project catalog. `fetch` is injectable, which is what
 * lets this run outside a browser.
 */
export async function connect(baseUrl: string, fetchImpl: FetchLike): Promise<string[]> {
  // #region connect
  const client = VellumClient.open(baseUrl, { fetch: fetchImpl });

  const { ready } = await client.readyz();
  if (!ready) throw new Error("server is not ready");

  await client.login("ada", "secret");         // stores the session; every later call carries it
  const projectIds = await client.projects.listProjects();

  return projectIds;
  // #endregion connect
}

// ---- recipe 2 · edit offline, push when you reconnect -----------------------------------------------------------

/**
 * The offline loop: check out once, edit with the network down, then push. `commitWithRebase` is the verb to reach for
 * — it commits first and reconciles only if the base turned out stale, which is what makes it safe to retry after an
 * uncertain commit (§14.3's idempotency token de-dupes our own in-flight change).
 */
export async function editOffline(ws: WorkspaceFacade): Promise<{ pendingWhileOffline: number; version: string }> {
  // #region offline-edit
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
  // #endregion offline-edit
}

// ---- recipe 3 · resolve a conflict -----------------------------------------------------------------------------

/**
 * When an update cannot reconcile, the engine parks the clashing pairs in an inbox instead of guessing. The app shows
 * them and re-merges under an explicit policy.
 */
export async function resolveAConflict(ws: WorkspaceFacade): Promise<{ parked: number; status: string }> {
  // #region resolve-conflict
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
  // #endregion resolve-conflict
}

// ---- recipe 4 · manage local client state ----------------------------------------------------------------------

/**
 * `WorkspaceAdmin` is the one object for local state: what is checked out, what it costs on disk, and the tiered ways
 * to get rid of it. The destructive verbs pair with an unsynced-work guard.
 */
export async function manageLocalState(admin: WorkspaceAdmin, projectId: string): Promise<{
  open: number;
  snapshotBytes: number;
  discarded: boolean;
}> {
  // #region local-state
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
  // #endregion local-state
}

// ---- fixtures (deliberately outside every quoted region) --------------------------------------------------------

/**
 * Assembles the in-process stack a recipe runs against: the real {@link WorkspaceHost}, stores and RPC, over a
 * scriptable endpoint and the orchestration-level {@link FakeBundle}. In a browser this is a `Worker` plus
 * `RepositoryEndpoint`; the app-facing half — `workspaceFacade(client)` — is identical either way.
 */
export function openLocalWorkspace(
  endpoint: SyncEndpoint,
  projectId = "doc",
): { ws: WorkspaceFacade; store: WorkspaceStore; registry: WorkspaceRegistry } {
  const store = new MemoryWorkspaceStore();
  const host = new WorkspaceHost({
    bundle: new FakeBundle(),
    store,
    pendingLog: new MemoryPendingLogStore(),
    endpoint,
    projectId,
  });
  const [appSide, engineSide] = loopback();
  serveEngine(engineSide, createWorkspaceHostEngine(host));
  return { ws: workspaceFacade(new WorkspaceClient(appSide)), store, registry: new WorkspaceRegistry(store) };
}
