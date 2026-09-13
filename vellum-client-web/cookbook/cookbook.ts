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
 * different tier — the engine-soak, browser-storage and multi-process harnesses in `torture/` and `e2e/` — so these recipes deliberately do not duplicate it;
 * they exist to keep the *documented shape of the API* honest.
 */
import { VellumClient } from "../src/client.js";
import type { FetchLike } from "../src/transport.js";
import { LeaseExpiredError, LockUnavailableError, WorkspaceBusyError } from "../src/errors.js";
import { rememberSession, restoreSession, WebStorageSessionStore, type StorageLike } from "../src/auth/session.js";
import { ConnectivityMonitor, readinessProbe, type Connectivity } from "../src/net/connectivity.js";
import { WorkspaceAdmin } from "../src/admin/workspace-admin.js";
import { AttachmentService } from "../src/files/attachments.js";
import type { BlobCache } from "../src/files/blob-cache.js";
import type { BlobTransport } from "../src/files/blob-transport.js";
import { MemoryPendingLogStore } from "../src/pending/store.js";
import { loopback } from "../src/runtime/protocol.js";
import { serveEngine } from "../src/runtime/host.js";
import { WorkspaceClient } from "../src/runtime/client.js";
import { workspaceFacade, type WorkspaceFacade } from "../src/runtime/facade.js";
import { WorkspaceHost, createWorkspaceHostEngine, type SyncEndpoint } from "../src/runtime/workspace-host.js";
import { WorkspaceRegistry } from "../src/workspace/registry.js";
import { MemoryWorkspaceStore, type WorkspaceStore } from "../src/workspace/store.js";
import { FakeBundle, FileAwareBundle } from "../test/fake-engine.js";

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

  return { pendingWhileOffline: dirty ? pendingWhileOffline : 0, version: pushed.commit.version };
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

// ---- recipe 9 · stay signed in across a reload ------------------------------------------------------------------

/**
 * The first thing that breaks in an SPA after login is the reload. `VellumClient` holds the session in memory only, on
 * purpose — persistence is opt-in because a session id is a bearer token. This is what opting in looks like.
 */
export async function staySignedIn(
  baseUrl: string,
  fetchImpl: FetchLike,
  storage: StorageLike,
): Promise<{ resumed: boolean; username?: string }> {
  // #region restore-session
  // `sessionStorage` is the shared-device choice (cleared when the tab closes); `localStorage` survives a restart.
  const sessions = new WebStorageSessionStore(storage);
  const client = VellumClient.open(baseUrl, { fetch: fetchImpl });

  // On boot, before showing a login form: adopt what the last visit stored. Returns null when there is nothing,
  // or when the stored id belongs to a different server — a token is never cross-adopted.
  const restored = await restoreSession(sessions, client);

  if (!restored) {
    await client.login("ada", "secret");
    // Persist the session **id**, never the password: a token the server can revoke, not a reusable credential.
    await rememberSession(sessions, client, { username: "ada" });
  }

  // A restored id is a hint, not a proof. The first real call is what re-validates it — handle a 401 here by
  // clearing the store and falling back to the login form.
  await client.projects.listProjects();
  // #endregion restore-session

  return { resumed: restored !== null, ...(restored?.username ? { username: restored.username } : {}) };
}

// ---- recipe 10 · render connectivity, do not guess it -----------------------------------------------------------

/**
 * Connectivity is a signal, not a mode. The monitor learns from the calls the app already makes and never busy-polls
 * while healthy; going offline for the *server* does not stop the workspace, which is the whole point of the tier.
 */
export async function trackConnectivity(
  client: VellumClient,
  render: (state: Connectivity) => void,
): Promise<Connectivity> {
  // #region connectivity
  const monitor = new ConnectivityMonitor();
  const stop = monitor.subscribe(render); // "online" | "offline" | "checking" — fired only on a real transition

  // Learn passively from a call the app was making anyway. `observe` classifies the outcome and rethrows
  // unchanged, so it is transparent: a NetworkError means unreachable, any other error means the server answered.
  try {
    await monitor.observe(client.projects.listProjects());
  } catch {
    // Handle the failure as the feature requires — the monitor has already recorded what it meant.
  }

  // Only when in doubt, confirm once. In a browser, `bindNavigatorConnectivity(monitor, readinessProbe(client))`
  // wires the window's online/offline events to this same probe, so a reconnect confirms instead of assuming.
  const state = await monitor.checkNow(readinessProbe(client));

  stop();
  return state;
  // #endregion connectivity
}

// ---- recipe 11 · expect another tab to hold the workspace -------------------------------------------------------

/**
 * One workspace, one writer, per browser — enforced by an OPFS lock the second tab cannot take. This is a normal
 * state of a multi-tab app, not a failure, and the SDK gives it a type so it need not be matched on a message.
 */
export async function openOrDeferToTheOtherTab(
  open: () => Promise<WorkspaceFacade>,
): Promise<{ mode: "editing" | "read-only"; message?: string }> {
  // #region single-writer
  try {
    const ws = await open(); // your `new Worker(…)` + `connectMergeCoreWorker(…)`
    await ws.checkout();
    return { mode: "editing" };
  } catch (error) {
    if (error instanceof WorkspaceBusyError) {
      // Another tab of this browser holds the single-writer lock. Do not retry in a loop — defer to it, and offer
      // a read-only view. The lock is released when that tab closes the workspace.
      return { mode: "read-only", message: "This project is open for editing in another tab." };
    }
    throw error; // anything else is a real failure
  }
  // #endregion single-writer
}

// ---- recipe 12 · shed local state under storage pressure --------------------------------------------------------

/**
 * The browser can evict an origin's storage, and an offline-first app is exactly the kind that fills it. Shedding in
 * the right order is what keeps eviction from costing a user their unsynced work.
 */
export async function shedUnderPressure(admin: WorkspaceAdmin): Promise<{ tight: boolean; forgotten: string[] }> {
  // #region storage-pressure
  const report = await admin.usage();
  const estimate = report.estimate; // navigator.storage.estimate(), where the browser offers it
  const tight = estimate?.quota ? (estimate.usage ?? 0) / estimate.quota > 0.9 : false;

  const forgotten: string[] = [];
  if (tight) {
    // 1. Derived state first — always safe, always re-fetchable.
    await admin.clearCaches();

    // 2. Then whole workspaces, but only ones the server has already seen. `hasUnsyncedWork` is the guard that
    //    makes this policy safe to run automatically; without it this loop would silently destroy a user's work.
    for (const entry of await admin.list()) {
      if (!(await admin.hasUnsyncedWork(entry.projectId))) {
        await admin.forget(entry.projectId);
        forgotten.push(entry.projectId);
      }
    }
  }
  // #endregion storage-pressure

  return { tight, forgotten };
}

// ---- recipe 13 · attach a file offline -------------------------------------------------------------------------

/**
 * An attachment's content does not travel in the version history — it lives in the content-addressed blob store, and
 * the project holds only a hash. That split is what lets a user attach a file with no connection, and it is also the
 * one way an offline-first app can publish something broken: a reference whose bytes nobody has.
 */
export async function attachAFile(
  ws: WorkspaceFacade,
  blobs: BlobTransport,
  cache: BlobCache,
  folderId: string,
  name: string,
  content: Uint8Array,
): Promise<{ hash: string; uploaded: number; readBack: Uint8Array }> {
  // #region attachments
  // The cache must be durable — in a browser, `await IndexedDbBlobCache.open()`. Between the attach and the upload
  // the user's file exists nowhere else, so a cache that a reload clears turns a pending attachment into a
  // reference to nothing.
  const files = new AttachmentService(ws, blobs, { cache });

  // Attaching is entirely local: hash the bytes, cache them, record a `File` node pointing at the hash. No network,
  // so this works on a plane, and identical content attached twice stores one blob.
  const attached = await files.attach(folderId, name, content, "application/pdf");

  // It reads back the whole time it is pending, from the cache — the user never sees a file they cannot open.
  const readBack = await files.open(attached);

  // One call, because the order is not a preference: content up first, then the commit that publishes the
  // reference. Commit first and the next client to check out gets a `File` node whose bytes nobody can serve —
  // and nothing about the project looks wrong until someone opens it.
  const { uploaded } = await files.commitWithAttachments(`add ${name}`);
  // #endregion attachments

  return { hash: attached.blobHash, uploaded, readBack };
}

// ---- recipe 14 · branch and merge ------------------------------------------------------------------------------

/**
 * Branching is cheap and merging is a commit — the two facts an app's UI should be built on. A branch is a *pointer*
 * at a version, so creating one costs nothing and destroys nothing; merging is an ordinary optimistic commit that
 * happens to carry a second parent.
 */
export async function branchAndMerge(
  ws: WorkspaceFacade,
  name: string,
): Promise<{ created: string; status: string }> {
  // #region branch-merge
  // A branch starts at a version — here, wherever this workspace currently is. Nothing is copied; its head *is*
  // that version until something is committed onto it, which is why this is safe to offer as an ordinary action.
  const branch = await ws.createBranch(name);

  // This workspace stays on its own branch: switching it in place would strand the pending log, whose operations
  // were recorded against the branch it is on. `BranchWorkspaces` holds one workspace per branch and does the
  // switching — including giving each branch its own storage slot, without which they share a snapshot.
  const all = await ws.branches(); // [{ name, head }] — enough for a picker, no round trip per branch

  // …work happens on both branches, over hours or days…

  // Merging brings the other branch's work since the fork into this one, as a single merge commit whose second
  // parent is that branch's tip. Only the fork-point-onward work is carried: the fork is computed from the two
  // histories, not assumed.
  const outcome = await ws.mergeFrom(name, "PreferLocal");

  if (outcome.status === "ABORTED") {
    // A hard conflict stops the merge *before* anything is committed — show the clusters and let the user choose,
    // exactly as recipe 3 does for an update. A half-landed merge would be far worse than none.
    console.log("merge conflicts", outcome.conflicts);
  }
  // #endregion branch-merge

  return { created: branch.name, status: `${outcome.status}:${all.length}` };
}

// ---- recipe 15 · save under the project lock -------------------------------------------------------------------

/**
 * The serialized push, and — the part worth documenting — how its three refusals differ.
 *
 * <p>Driven by `cookbook.test.ts` down all three branches, because which one a caller meets is a property of timing
 * rather than of the code: the happy path, a lease this client outran, and a lock another client holds. They need
 * different words and different work, and two of the three are not the user's fault.
 */
export async function saveUnderTheProjectLock(ws: WorkspaceFacade): Promise<string> {
  // #region locked-save
  // Reach for this only when writers must not interleave AT ALL. `commitWithRebase` is the default push: it commits
  // first, so an uncertain commit is safe to retry, and it never blocks anyone. `syncLocked` serializes the project
  // — every other client's commit is refused for as long as this section runs — and holds a *lease*, so the section
  // itself can fail in a way the optimistic path cannot.
  try {
    const out = await ws.syncLocked("locked save");
    return out.phase === "commit"
      ? `saved as ${out.commit.version}`
      : "a hard conflict needs resolving before this can save — see recipe 3";
  } catch (error) {
    // OUR OWN lease ran out. A holder that dies must not block the project forever, and from the server's side a
    // slow holder looks exactly like a dead one — so a section that outlives its lease loses the project and its
    // commit is refused after all the merge work. Nothing was committed and the pending edits are intact, but the
    // merge was computed against a project we no longer owned: REDO the sync, do not resend it. Recurrence is a
    // sizing problem — the section is too wide, or the lease too short — not a reason to retry harder.
    if (error instanceof LeaseExpiredError) {
      return `this save ran ${error.heldForMillis} ms and outlived its turn; starting it again`;
    }

    // SOMEONE ELSE holds the lock. Wait — do not update: updating cannot release another client's lock, and if we
    // are already at head it is a round trip that changes nothing. `retryAfterSeconds` is the holder's remaining
    // lease: a CEILING on the wait, not a delay to sleep out. A lock is held for about a millisecond in practice
    // against a 30-second lease, so backing off and retrying beats waiting it out by four orders of magnitude.
    if (error instanceof LockUnavailableError) {
      return "someone else is saving right now; waiting for them to finish";
    }

    // Anything else is not contention — an outage, or a bug. Let it propagate: reporting a server that has stopped
    // answering as "someone else is saving" sends a retry loop at a database that cannot serve it.
    throw error;
  }
  // #endregion locked-save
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
  options: { materializeElements?: boolean; leaseRenewalMillis?: number } = {},
): { ws: WorkspaceFacade; store: WorkspaceStore; registry: WorkspaceRegistry } {
  const store = new MemoryWorkspaceStore();
  const host = new WorkspaceHost({
    // `FakeBundle` models base-vs-pending and returns an opaque working project, which is all most recipes read.
    // The attachment recipe reads the *element list*, so it asks for the variant that materializes one.
    bundle: options.materializeElements ? new FileAwareBundle() : new FakeBundle(),
    store,
    pendingLog: new MemoryPendingLogStore(),
    endpoint,
    projectId,
    // Only the locked-save recipe sets this: its lease has to lapse inside a test-sized section, and the production
    // default is ten seconds.
    ...(options.leaseRenewalMillis === undefined ? {} : { leaseRenewalMillis: options.leaseRenewalMillis }),
  });
  const [appSide, engineSide] = loopback();
  serveEngine(engineSide, createWorkspaceHostEngine(host));
  return { ws: workspaceFacade(new WorkspaceClient(appSide)), store, registry: new WorkspaceRegistry(store) };
}
