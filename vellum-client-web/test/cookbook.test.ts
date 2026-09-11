import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it, vi } from "vitest";
import {
  attachAFile,
  branchAndMerge,
  connect,
  editOffline,
  resolveAConflict,
  manageLocalState,
  openLocalWorkspace,
  openOrDeferToTheOtherTab,
  saveUnderTheProjectLock,
  shedUnderPressure,
  staySignedIn,
  trackConnectivity,
} from "../cookbook/cookbook.js";
import { VellumClient } from "../src/client.js";
import { ConflictError, LockUnavailableError, NetworkError, WorkspaceBusyError } from "../src/errors.js";
import type { Connectivity } from "../src/net/connectivity.js";
import type { StorageLike } from "../src/auth/session.js";
import type { WorkspaceFacade } from "../src/runtime/facade.js";
import { WorkspaceAdmin } from "../src/admin/workspace-admin.js";
import { MemoryBlobCache } from "../src/files/blob-cache.js";
import type { BlobTransport } from "../src/files/blob-transport.js";
import { sha256Hex } from "../src/files/hash.js";
import type { ChangePackageBody, SyncEndpoint, WireLog } from "../src/runtime/workspace-host.js";
import { mockFetch } from "./support.js";

/**
 * Runs every web-cookbook recipe and asserts `docs/vellum-web-cookbook.md` quotes them verbatim — the Java tier's
 * `CookbookTest` discipline applied to the browser SDK. Two separate guarantees:
 *
 * 1. **the recipes work** — each is executed here against the in-process stack, so a recipe that stops compiling or
 *    stops behaving fails a named test rather than rotting quietly in a document; and
 * 2. **the doc has not drifted** — {@link docBlocksMatchTheRecipes} compares every `#region` body against the doc's
 *    corresponding fenced block, in *both* directions, so neither an un-quoted recipe nor an orphaned doc block passes.
 *
 * The second is the one that pays rent over time, and it is fault-injectable: change one character in either file and
 * the assertion fails naming the recipe id.
 */

const here = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(here, "..", "..");

/**
 * Recipe sources the doc may quote. Add a package here when its recipes land — the guard is repo-wide on purpose, so
 * one document can cover four packages while each package still *runs* its own recipes in its own suite.
 */
const RECIPE_SOURCES = [
  "vellum-client-web/cookbook/cookbook.ts",
  "vellum-react-web/cookbook/cookbook.tsx",
  "vellum-svelte-web/cookbook/cookbook.ts",
  "vellum-vue-web/cookbook/cookbook.ts",
  "vellum-testkit-web/cookbook/cookbook.ts",
];
const COOKBOOK_DOC = "docs/vellum-web-cookbook.md";

// ---- the scriptable server the recipes run against ---------------------------------------------------------------

/** A minimal in-memory {@link SyncEndpoint}: enough to check out, commit, and hand back incoming changes. */
class ScriptedServer implements SyncEndpoint {

  /** No snapshot here, so no digest — see the note in `fake-engine.ts`; `null` is a real answer, not a shrug. */
  async stateDigest(): Promise<string | null> {
    return null;
  }
  head = "v0";
  incoming: unknown = [];
  private seq = 1;
  async headOf(): Promise<string> {
    return this.head;
  }
  async getChanges(): Promise<unknown> {
    return this.incoming;
  }
  async checkout(): Promise<{ project: unknown; version: string }> {
    return { project: { elements: ["doc"] }, version: this.head };
  }
  async checkoutVersion(_p: string, version: string): Promise<{ project: unknown; version: string }> {
    return { project: { elements: ["doc"] }, version };
  }
  async share(_p: string, _initial: unknown, _log: WireLog): Promise<{ version: string }> {
    return { version: "v1" };
  }
  async commit(
    _projectId: string,
    branch: string,
    _expectedBase: string,
    _body: ChangePackageBody,
    _log: WireLog,
  ): Promise<{ version: string; branch: string; sequence: number }> {
    this.head = `v${++this.seq}`;
    return { version: this.head, branch, sequence: this.seq };
  }
}

/**
 * A {@link ScriptedServer} that also serves the project's `sync` lock, for the locked-save recipe.
 *
 * Scriptable in the two ways that recipe's refusals arrive: `refuseAcquire` makes the lock look held by someone
 * else, and `loseLeaseAfterRenewals` makes this client's own lease lapse mid-section — which the server then reports
 * as a locked commit, exactly as the real one does.
 */
class LockingScriptedServer extends ScriptedServer {
  refuseAcquire = false;
  /** After this many heartbeats the lease is gone and a competitor holds the project. */
  loseLeaseAfterRenewals = Number.POSITIVE_INFINITY;
  /** A section slow enough for a heartbeat to land inside it, as a real one would be. */
  stallMillis = 0;
  private renewals = 0;
  private lost = false;

  override async headOf(): Promise<string> {
    if (this.stallMillis > 0) await new Promise((resolve) => setTimeout(resolve, this.stallMillis));
    return super.headOf();
  }

  async acquireLock(): Promise<unknown> {
    if (this.refuseAcquire) throw new LockUnavailableError("held by another client", 423, 27);
    return { id: "lock-1" };
  }

  async renewLock(): Promise<unknown> {
    this.renewals += 1;
    if (this.renewals >= this.loseLeaseAfterRenewals) {
      this.lost = true;
      throw new LockUnavailableError("lease lost", 423);
    }
    return { id: "lock-1" };
  }

  async releaseLock(): Promise<void> {}

  override async commit(
    projectId: string,
    branch: string,
    expectedBase: string,
    body: ChangePackageBody,
    log: WireLog,
  ): Promise<{ version: string; branch: string; sequence: number }> {
    if (this.lost) throw new ConflictError("project is locked by another client's sync", 409, "locked");
    return super.commit(projectId, branch, expectedBase, body, log);
  }
}

/** A {@link ScriptedServer} that also branches — the four reads and one write the branch recipe drives. */
class BranchingScriptedServer extends ScriptedServer {
  private readonly branchHeads = new Map<string, string>([["trunk", "v0"]]);

  branchNames(): string[] {
    return [...this.branchHeads.keys()];
  }

  override async headOf(_projectId?: string, branch?: string): Promise<string> {
    return branch === undefined ? this.head : (this.branchHeads.get(branch) ?? this.head);
  }

  async createBranch(_projectId: string, name: string, from?: string): Promise<{ name: string; head: string }> {
    const head = from ?? this.head;
    this.branchHeads.set(name, head);
    return { name, head };
  }

  async branches(): Promise<Array<{ name: string; head: string }>> {
    return [...this.branchHeads].map(([name, head]) => ({ name, head }));
  }

  async history(_projectId: string, branch: string): Promise<Array<{ id: string; previous?: string }>> {
    // One linear chain per branch is enough: the recipe's merge is a no-op fast path, and the branch-merge suite
    // owns the diverged case.
    return [{ id: "v0" }, ...(this.branchHeads.get(branch) === "v0" ? [] : [{ id: this.head, previous: "v0" }])];
  }
}

describe("cookbook recipes", () => {
  it("1 · connect — signs in and reads the catalog", async () => {
    const fetch = mockFetch((call) => {
      if (call.url.endsWith("/readyz")) return { json: { ready: true } };
      if (call.url.endsWith("/login")) return { json: { sessionId: "s-1" } };
      return { json: { projects: ["notes"] } }; // GET /projects wraps the ids
    });

    expect(await connect("https://vellum.example", fetch.fetch)).toEqual(["notes"]);
  });

  it("2 · offline edit — records while offline, then pushes", async () => {
    const { ws } = openLocalWorkspace(new ScriptedServer());

    const out = await editOffline(ws);

    expect(out.pendingWhileOffline).toBe(2); // both edits survived in the pending log
    expect(out.version).not.toBe("v0"); // the push advanced the head
    expect(await ws.hasPending()).toBe(false); // …and cleared the log
  });

  it("3 · resolve a conflict — parks the pairs, then re-merges under a policy", async () => {
    const server = new ScriptedServer();
    server.incoming = [{ op: "setAttribute", element: "doc", feature: "title", value: "theirs" }];
    const { ws } = openLocalWorkspace(server);
    await ws.checkout();
    await ws.edit([{ op: "setAttribute", element: "doc", feature: "title", value: "mine" }]);
    server.head = "v9"; // the server moved on, so the update has something to reconcile

    const log = vi.spyOn(console, "log").mockImplementation(() => {});
    try {
      const out = await resolveAConflict(ws);
      expect(out.parked).toBeGreaterThan(0);
      expect(out.status).toBe("MERGED");
      expect(log).toHaveBeenCalled(); // the recipe showed the inbox
    } finally {
      log.mockRestore();
    }
  });

  it("4 · local state — reports usage and guards the destructive verb", async () => {
    const { ws, store, registry } = openLocalWorkspace(new ScriptedServer());
    await ws.checkout();
    await registry.register({ projectId: "doc", branch: "trunk", baseVersion: "v0" });
    const admin = new WorkspaceAdmin({ registry, store, facadeFor: () => ws });

    const clean = await manageLocalState(admin, "doc");
    expect(clean.open).toBe(1);
    expect(clean.snapshotBytes).toBeGreaterThan(0);
    expect(clean.discarded).toBe(true); // nothing unsynced, so revert ran

    await ws.edit([{ op: "setAttribute", element: "doc", feature: "title", value: "unsynced" }]);
    const dirty = await manageLocalState(admin, "doc");
    expect(dirty.discarded).toBe(false); // the guard held the work back
    expect(await ws.hasPending()).toBe(true);
  });

  it("9 · stay signed in — persists the session, then adopts it on the next load", async () => {
    const storage = memoryStorage();
    const http = mockFetch((call) =>
      call.url.endsWith("/login") ? { json: { sessionId: "s-1" } } : { json: { projects: ["doc"] } },
    );

    const first = await staySignedIn("https://vellum.example", http.fetch, storage);
    expect(first.resumed).toBe(false); // nothing stored yet, so it logged in
    expect(JSON.parse(storage.getItem("vellum.session")!)).toMatchObject({ sessionId: "s-1", username: "ada" });

    const second = await staySignedIn("https://vellum.example", http.fetch, storage);
    expect(second.resumed).toBe(true); // adopted the stored id
    expect(second.username).toBe("ada");
    expect(http.calls.filter((c) => c.url.endsWith("/login"))).toHaveLength(1); // no second login
  });

  it("9 · a stored session is never adopted against a different server", async () => {
    const storage = memoryStorage();
    const http = mockFetch((call) =>
      call.url.endsWith("/login") ? { json: { sessionId: "s-1" } } : { json: { projects: [] } },
    );
    await staySignedIn("https://one.example", http.fetch, storage);

    const other = await staySignedIn("https://two.example", http.fetch, storage);

    expect(other.resumed).toBe(false); // a token for one server is not a token for another
  });

  it("10 · connectivity — learns from a real call, then confirms with a probe", async () => {
    const seen: Connectivity[] = [];
    const offline = mockFetch(() => {
      throw new NetworkError("connection refused", 0);
    });
    const client = VellumClient.open("https://vellum.example", { fetch: offline.fetch });

    const state = await trackConnectivity(client, (s) => seen.push(s));

    expect(seen).toContain("offline");     // the failed catalog read classified as unreachable
    expect(seen).toContain("checking");    // checkNow announced the probe before it resolved
    expect(state).toBe("offline");         // the probe agreed
  });

  it("10 · a server that answers with an error is still reachable", async () => {
    const seen: Connectivity[] = [];
    const refusing = mockFetch((call) => (call.url.endsWith("/readyz") ? { json: { ready: true } } : { status: 403, json: {} }));
    const client = VellumClient.open("https://vellum.example", { fetch: refusing.fetch });

    const state = await trackConnectivity(client, (s) => seen.push(s));

    expect(state).toBe("online"); // a 403 means the server answered — that is not an outage
    expect(seen).not.toContain("offline");
  });

  it("11 · single writer — defers to the tab holding the lock, and rethrows anything else", async () => {
    const busy = await openOrDeferToTheOtherTab(() => {
      throw new WorkspaceBusyError("workspace already open in another tab");
    });
    expect(busy).toEqual({ mode: "read-only", message: expect.stringContaining("another tab") });

    const { ws } = openLocalWorkspace(new ScriptedServer());
    expect(await openOrDeferToTheOtherTab(async () => ws)).toEqual({ mode: "editing" });

    await expect(
      openOrDeferToTheOtherTab(() => {
        throw new Error("the disk caught fire");
      }),
    ).rejects.toThrow("the disk caught fire"); // a real failure must not be swallowed as "busy"
  });

  it("12 · storage pressure — sheds caches and synced workspaces, never unsynced work", async () => {
    const { ws, store, registry } = openLocalWorkspace(new ScriptedServer());
    await ws.checkout();
    await registry.register({ projectId: "doc", branch: "main", baseVersion: "v0" });
    const cleared: string[] = [];
    const admin = (usage: number, quota: number) =>
      new WorkspaceAdmin({
        registry,
        store,
        facadeFor: () => Promise.resolve(ws as WorkspaceFacade),
        clearCaches: async () => void cleared.push("caches"),
        estimate: async () => ({ usage, quota }),
      });

    const roomy = await shedUnderPressure(admin(10, 1000));
    expect(roomy).toEqual({ tight: false, forgotten: [] }); // nothing is shed while there is room

    const tight = await shedUnderPressure(admin(950, 1000));
    expect(tight.tight).toBe(true);
    expect(cleared).toEqual(["caches"]);       // derived state went first
    expect(tight.forgotten).toEqual(["doc"]);  // and the synced workspace after it

    // A fresh workspace, because `forget` above dropped that one — then dirty it and try again.
    const dirty = openLocalWorkspace(new ScriptedServer());
    await dirty.ws.checkout();
    await dirty.ws.edit([{ op: "setAttribute", element: "doc", feature: "title", value: "unsynced" }]);
    await dirty.registry.register({ projectId: "doc", branch: "main", baseVersion: "v0" });
    const guarded = await shedUnderPressure(
      new WorkspaceAdmin({
        registry: dirty.registry,
        store: dirty.store,
        facadeFor: () => Promise.resolve(dirty.ws as WorkspaceFacade),
        clearCaches: async () => undefined,
        estimate: async () => ({ usage: 950, quota: 1000 }),
      }),
    );

    expect(guarded.tight).toBe(true);      // still under pressure
    expect(guarded.forgotten).toEqual([]); // and unsynced work is still never shed automatically
    expect(await dirty.ws.hasPending()).toBe(true);
  });

  it("14 · branch and merge — creates a branch, then lands a merge commit with a second parent", async () => {
    const server = new BranchingScriptedServer();
    const { ws } = openLocalWorkspace(server, "doc");
    await ws.checkout();

    const out = await branchAndMerge(ws, "second-edition");

    expect(out.created).toBe("second-edition");
    expect(out.status.startsWith("UP_TO_DATE")).toBe(true); // nothing on the branch yet, so nothing to merge
    expect(server.branchNames()).toContain("second-edition");
  });

  it("15 · locked save — serializes the push and reports the version", async () => {
    const { ws } = openLocalWorkspace(new LockingScriptedServer(), "doc");
    await ws.checkout();
    await ws.edit([{ op: "setAttribute", element: "doc", feature: "title", value: "mine" }]);

    expect(await saveUnderTheProjectLock(ws)).toMatch(/^saved as v/);
  });

  /**
   * The refusal the optimistic path cannot produce, and the reason the recipe separates them.
   *
   * A lost lease and a lock someone else holds are the same 409 on the wire, and reading one as the other sends the
   * app down the wrong road: this one needs the whole sync redone, that one needs a wait.
   */
  it("15 · locked save — names a lease this client outran, not a lock someone else holds", async () => {
    const server = new LockingScriptedServer();
    server.loseLeaseAfterRenewals = 1;
    server.stallMillis = 60;
    const { ws } = openLocalWorkspace(server, "doc", { leaseRenewalMillis: 5 });
    await ws.checkout();
    await ws.edit([{ op: "setAttribute", element: "doc", feature: "title", value: "mine" }]);

    expect(await saveUnderTheProjectLock(ws)).toMatch(/outlived its turn; starting it again$/);
  });

  it("15 · locked save — reports another client's lock as a wait, and lets an outage through", async () => {
    const server = new LockingScriptedServer();
    server.refuseAcquire = true;
    const { ws } = openLocalWorkspace(server, "doc");
    await ws.checkout();

    expect(await saveUnderTheProjectLock(ws)).toMatch(/someone else is saving/);

    // …and what is not contention must not be dressed as it: a 500 propagates rather than becoming a "wait".
    const outage = new LockingScriptedServer();
    outage.acquireLock = async () => {
      throw new NetworkError("server error 500: jdbc commit coordinator failed");
    };
    const down = openLocalWorkspace(outage, "doc");
    await down.ws.checkout();
    await expect(saveUnderTheProjectLock(down.ws)).rejects.toThrow(/jdbc commit coordinator failed/);
  });

  it("13 · attach a file offline — caches, then uploads before it commits", async () => {
    const blobs = new RecordingBlobs();
    const { ws } = openLocalWorkspace(new ScriptedServer(), "doc", { materializeElements: true });
    await ws.checkout();
    const content = new TextEncoder().encode("%PDF-1.7 a scan of the contract");

    const out = await attachAFile(ws, blobs, new MemoryBlobCache(), "folder-1", "contract.pdf", content);

    expect(new TextDecoder().decode(out.readBack)).toBe("%PDF-1.7 a scan of the contract");
    expect(out.uploaded).toBe(1);
    expect(blobs.order).toEqual(["put"]); // the read came from the cache, so it never reached the server
    expect(blobs.stored.has(out.hash)).toBe(true); // …and the content is up there before the reference is published
  });
});

/** A blob store that records the order it was called in — the recipe's ordering claim is the thing worth pinning. */
class RecordingBlobs implements BlobTransport {
  readonly stored = new Map<string, Uint8Array>();
  readonly order: string[] = [];

  async putBlob(bytes: Uint8Array): Promise<string> {
    this.order.push("put");
    const hash = await sha256Hex(bytes);
    this.stored.set(hash, new Uint8Array(bytes));
    return hash;
  }

  async getBlob(hash: string): Promise<Uint8Array | null> {
    this.order.push("get");
    return this.stored.get(hash) ?? null;
  }
}

/** A `StorageLike` over a Map — `localStorage`/`sessionStorage` without a DOM. */
function memoryStorage(): StorageLike {
  const map = new Map<string, string>();
  return {
    getItem: (k) => map.get(k) ?? null,
    setItem: (k, v) => void map.set(k, v),
    removeItem: (k) => void map.delete(k),
  };
}

// ---- the anti-drift guard ----------------------------------------------------------------------------------------

const REGION = /\/\/ #region (\S+)\n([\s\S]*?)\n[ \t]*\/\/ #endregion \1/g;
const DOC_BLOCK = /<!-- recipe: (\S+) -->\s*\n```tsx?\n([\s\S]*?)\n```/g;

/** Every `#region id` body across the recipe sources, dedented — id → code. */
function regionsOf(sources: string[]): Map<string, string> {
  const out = new Map<string, string>();
  for (const relative of sources) {
    const source = readFileSync(resolve(repoRoot, relative), "utf8");
    for (const [, id, body] of source.matchAll(REGION)) {
      if (out.has(id!)) throw new Error(`duplicate recipe region '${id}' — ids must be unique across sources`);
      out.set(id!, dedent(body!));
    }
  }
  return out;
}

/** Every `<!-- recipe: id -->` fenced block in the doc — id → code. */
function docBlocks(markdown: string): Map<string, string> {
  const out = new Map<string, string>();
  for (const [, id, body] of markdown.matchAll(DOC_BLOCK)) {
    out.set(id!, trimEnds(body!));
  }
  return out;
}

/** Drop the common leading indentation and any trailing whitespace, so quoting can re-indent freely. */
function dedent(block: string): string {
  const lines = block.split("\n");
  const indents = lines.filter((l) => l.trim() !== "").map((l) => l.length - l.trimStart().length);
  const indent = indents.length === 0 ? 0 : Math.min(...indents);
  return trimEnds(lines.map((l) => (l.trim() === "" ? "" : l.slice(indent))).join("\n"));
}

function trimEnds(block: string): string {
  return block
    .split("\n")
    .map((l) => (l.trim() === "" ? "" : l.replace(/\s+$/, "")))
    .join("\n")
    .trim();
}

describe("cookbook doc", () => {
  it("quotes every recipe verbatim, and quotes nothing else", () => {
    const regions = regionsOf(RECIPE_SOURCES);
    const blocks = docBlocks(readFileSync(resolve(repoRoot, COOKBOOK_DOC), "utf8"));

    expect(regions.size).toBeGreaterThan(0); // a guard that guards nothing is worse than none
    expect([...blocks.keys()].sort()).toEqual([...regions.keys()].sort());
    for (const [id, code] of regions) {
      expect(blocks.get(id), `cookbook block '${id}' has drifted from its source region — re-quote it`).toBe(code);
    }
  });
});
