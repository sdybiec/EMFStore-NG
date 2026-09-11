import { describe, expect, it } from "vitest";
import { DEFAULT_BRANCH, mergeBase } from "../src/branches.js";
import { RepositoryEndpoint } from "../src/endpoint.js";
import { VellumTransport } from "../src/transport.js";
import { loopback } from "../src/runtime/protocol.js";
import { serveEngine } from "../src/runtime/host.js";
import { WorkspaceClient } from "../src/runtime/client.js";
import { workspaceFacade, type WorkspaceFacade } from "../src/runtime/facade.js";
import {
  WorkspaceHost,
  createWorkspaceHostEngine,
  WORKSPACE_HOST_MUTATING_METHODS,
  type ChangePackageBody,
  type SyncEndpoint,
  type WireLog,
} from "../src/runtime/workspace-host.js";
import type { CommitReceipt } from "../src/endpoint.js";
import type { BranchInfo, VersionLink } from "../src/branches.js";
import { MemoryPendingLogStore } from "../src/pending/store.js";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { FakeBundle, FakeSession } from "./fake-engine.js";
import type { WorkspaceSession } from "../src/runtime/engine.js";
import { mockFetch } from "./support.js";

/**
 * Branch creation and cross-branch merge in the browser (spec §6; the Java tour's scene 13).
 *
 * Two properties carry the weight. **Only work done since the fork is merged** — a merge that started from the root
 * would re-apply the other branch's whole history and manufacture conflicts out of long-settled edits. And **the
 * merge commit carries a second parent**, because a merge whose model state is right but whose version graph is
 * wrong looks correct in the app and draws a lie in every history view.
 */

/** A branching in-memory server: version chains per branch, and the four reads a merge needs. */
class BranchingServer implements SyncEndpoint {

  /**
   * No snapshot here, so no digest — the honest answer for a fake that stores no versioned history.
   *
   * `null` is a real answer rather than a shrug: option B stores a digest only where a snapshot lands, so most
   * versions legitimately have none, and `verifyAgainstServer` reports that as `unverified` rather than folding
   * it into `agreed`. Required by `SyncEndpoint` rather than optional, which is how the compiler brought every
   * fake in this package here by name the moment the method was added.
   */
  async stateDigest(): Promise<string | null> {
    return null;
  }
  /** version id → its first parent (null at the root). */
  private readonly parents = new Map<string, string | null>();
  private readonly heads = new Map<string, string>();
  private readonly ops = new Map<string, unknown[]>();
  private seq = 0;
  /** Every commit the server accepted, with the second parent when it was a merge. */
  readonly commits: Array<{ branch: string; version: string; mergedFrom?: string; operations: unknown[] }> = [];

  constructor(branch = DEFAULT_BRANCH) {
    const root = this.mint(null);
    this.heads.set(branch, root);
  }

  private mint(parent: string | null, operations: unknown[] = []): string {
    const id = `v${this.seq++}`;
    this.parents.set(id, parent);
    this.ops.set(id, operations);
    return id;
  }

  /** Commits as another client would, straight onto a branch. */
  commitAs(branch: string, operations: unknown[]): string {
    const version = this.mint(this.heads.get(branch)!, operations);
    this.heads.set(branch, version);
    return version;
  }

  async headOf(_projectId: string, branch: string): Promise<string> {
    const head = this.heads.get(branch);
    if (head === undefined) throw new Error(`no such branch: ${branch}`);
    return head;
  }

  async getChanges(_projectId: string, from: string, to: string): Promise<unknown> {
    // Walk back from `to` through first parents to `from`, exactly as the server does.
    const span: unknown[] = [];
    for (let cursor: string | null = to; cursor !== null && cursor !== from; cursor = this.parents.get(cursor) ?? null) {
      span.unshift(...(this.ops.get(cursor) ?? []));
    }
    return span;
  }

  async history(_projectId: string, branch: string): Promise<VersionLink[]> {
    const chain: VersionLink[] = [];
    for (let cursor: string | null = this.heads.get(branch)!; cursor !== null; cursor = this.parents.get(cursor) ?? null) {
      const previous = this.parents.get(cursor);
      chain.unshift(previous ? { id: cursor, previous } : { id: cursor });
    }
    return chain; // root first, as `GET /history` returns it
  }

  async branches(): Promise<BranchInfo[]> {
    return [...this.heads].map(([name, head]) => ({ name, head }));
  }

  async createBranch(_projectId: string, name: string, from?: string): Promise<BranchInfo> {
    if (this.heads.has(name)) throw new Error(`branch already exists: ${name}`);
    const head = from ?? this.heads.get(DEFAULT_BRANCH)!;
    this.heads.set(name, head);
    return { name, head };
  }

  async checkout(_projectId: string, branch: string): Promise<{ project: unknown; version: string }> {
    return { project: { elements: [], at: this.heads.get(branch) }, version: this.heads.get(branch)! };
  }

  async checkoutVersion(_p: string, version: string): Promise<{ project: unknown; version: string }> {
    return { project: { elements: [] }, version };
  }

  async share(): Promise<{ version: string }> {
    return { version: this.heads.get(DEFAULT_BRANCH)! };
  }

  async commit(
    _projectId: string,
    branch: string,
    expectedBase: string,
    changePackage: ChangePackageBody,
    _log: WireLog,
    options?: { idempotencyKey?: string; mergedFrom?: string },
  ): Promise<CommitReceipt> {
    if (this.heads.get(branch) !== expectedBase) {
      throw new Error(`stale base ${expectedBase}; head is ${this.heads.get(branch)}`);
    }
    const operations = (changePackage.operations as unknown[] | undefined) ?? [];
    const version = this.commitAs(branch, operations);
    this.commits.push(
      options?.mergedFrom
        ? { branch, version, mergedFrom: options.mergedFrom, operations }
        : { branch, version, operations },
    );
    return { version, branch, sequence: this.seq };
  }
}

/**
 * {@link FakeBundle} models a reconcile by adopting the incoming span as the rebased local pending
 * (`pendingOps = incoming`), which is a fair stand-in when a test *has* local edits and a misleading one when it has
 * none: a workspace that merely caught up would look dirty. `mergeFrom` refuses to run on a dirty workspace, so
 * without this correction the guard would fire on every merge and the tests would pass for the wrong reason.
 * The real engine rebases the *local* ops — none here means none after.
 */
class RebasingSession extends FakeSession {
  override applyIncoming(incomingJson: string, policy: string, headVersion: string): string {
    const hadLocal = this.hasPending();
    const out = super.applyIncoming(incomingJson, policy, headVersion);
    if (!hadLocal) super.revert(); // nothing local went in, so nothing pending comes out
    return out;
  }
}

class RebasingBundle extends FakeBundle {
  override openSession(baseJson: string, _projectId: string, baseVersion: string): WorkspaceSession {
    return new RebasingSession(JSON.parse(baseJson), baseVersion);
  }

  /**
   * `FakeBundle.mergeJson` is a `"{}"` stub — no runtime test drove the standalone merge before `mergeFrom`, which
   * is the one verb that calls it directly rather than through a session. This stands in at the level this test
   * needs: under `PreferLocal` the side being merged in survives, so the merged pending is the `local` span — which
   * for a cross-branch merge is the other branch's work since the fork.
   *
   * The algebra itself is not under test here (the parity corpus and the torture tiers own that); what is under test
   * is that `mergeFrom` feeds it the right three arguments and commits what it returns.
   */
  override mergeJson(_baseJson: string, localJson: string, incomingJson: string, policy: string): string {
    const local = JSON.parse(localJson) as unknown[];
    const incoming = JSON.parse(incomingJson) as unknown[];
    if (policy === "AbortOnHardConflict" && incoming.length > 0) {
      return JSON.stringify({ status: "ABORTED", decisionCount: incoming.length, conflicts: [{ local, incoming }] });
    }
    return JSON.stringify({ status: "MERGED", decisionCount: local.length, mergedPending: local, mergedProject: {} });
  }
}

function openOn(server: BranchingServer, branch: string): WorkspaceFacade {
  const host = new WorkspaceHost({
    bundle: new RebasingBundle(),
    store: new MemoryWorkspaceStore(),
    pendingLog: new MemoryPendingLogStore(),
    endpoint: server,
    projectId: "proj",
    branch,
  });
  const [app, engine] = loopback();
  serveEngine(engine, createWorkspaceHostEngine(host), {
    mutatingMethods: WORKSPACE_HOST_MUTATING_METHODS,
    workspaceId: "proj",
  });
  return workspaceFacade(new WorkspaceClient(app));
}

describe("mergeBase", () => {
  const chain = (...ids: string[]): VersionLink[] =>
    ids.map((id, i) => (i === 0 ? { id } : { id, previous: ids[i - 1]! }));

  it("finds the newest shared version, not the root", () => {
    // trunk: v0 → v1 → v2 ;  feature: v0 → v1 → v9   (forked at v1)
    expect(mergeBase(chain("v0", "v1", "v2"), chain("v0", "v1", "v9"))).toBe("v1");
  });

  it("returns their head when they are already an ancestor of ours", () => {
    expect(mergeBase(chain("v0", "v1", "v2"), chain("v0", "v1"))).toBe("v1");
  });

  it("reports no shared ancestor rather than guessing one", () => {
    expect(mergeBase(chain("a0", "a1"), chain("b0", "b1"))).toBeNull();
  });
});

describe("branches over the endpoint", () => {
  const endpoint = (fetchImpl: ReturnType<typeof mockFetch>["fetch"]) =>
    new RepositoryEndpoint(new VellumTransport({ baseUrl: "https://vellum.example", fetch: fetchImpl }));

  it("creates a branch at a fork point", async () => {
    const http = mockFetch({ json: { name: "second-edition", head: "v4" } });

    expect(await endpoint(http.fetch).createBranch("p", "second-edition", "v4")).toEqual({
      name: "second-edition",
      head: "v4",
    });
    expect(http.last().method).toBe("POST");
    expect(http.last().url).toBe("https://vellum.example/projects/p/branches");
    expect(http.last().body).toEqual({ name: "second-edition", from: "v4" });
  });

  it("refuses a name that would corrupt the request before sending it", async () => {
    const http = mockFetch({ json: {} });

    await expect(endpoint(http.fetch).createBranch("p", "release/2.0")).rejects.toThrow(/not a usable branch name/);
    expect(http.calls).toHaveLength(0); // rejected locally, so nothing was sent
  });

  it("reads branches with their heads, and falls back to bare names", async () => {
    const withHeads = mockFetch({ json: { branches: ["trunk"], heads: [{ name: "trunk", head: "v7" }] } });
    expect(await endpoint(withHeads.fetch).branches("p")).toEqual([{ name: "trunk", head: "v7" }]);

    const namesOnly = mockFetch({ json: { branches: ["trunk", "old"] } });
    expect(await endpoint(namesOnly.fetch).branches("p")).toEqual([{ name: "trunk" }, { name: "old" }]);
  });

  it("sends mergedFrom as a query parameter on the ordinary commit route", async () => {
    const http = mockFetch({ json: { version: "v9", branch: "trunk", sequence: 9 } });

    await endpoint(http.fetch).commit("p", "trunk", "v8", { operations: [] }, {}, { mergedFrom: "v5" });

    expect(http.last().url).toBe("https://vellum.example/projects/p/commit?branch=trunk&mergedFrom=v5");
  });

  it("keeps mergedFrom when a large merge auto-routes to the streaming path", async () => {
    // The size threshold is invisible to the caller, so a merge big enough to stream must not quietly become an
    // ordinary commit — the model state would be right and the version graph would silently lose the merge edge.
    const http = mockFetch({ json: { version: "v9", branch: "trunk", sequence: 9 } });
    const operations = Array.from({ length: 3 }, (_, i) => ({ op: i }));

    await endpoint(http.fetch).commit("p", "trunk", "v8", { operations }, {}, { mergedFrom: "v5", streamThreshold: 2 });

    expect(http.last().url).toBe("https://vellum.example/projects/p/commit-stream?branch=trunk&mergedFrom=v5");
  });

  it("carries mergedFrom on the streaming path too", async () => {
    const http = mockFetch({ json: { version: "v9", branch: "trunk", sequence: 9 } });

    await endpoint(http.fetch).commitStream("p", "trunk", "v8", [{ op: 1 }], {}, { mergedFrom: "v5" });

    expect(http.last().url).toBe("https://vellum.example/projects/p/commit-stream?branch=trunk&mergedFrom=v5");
  });
});

describe("WorkspaceFacade branch verbs", () => {
  it("lists branches and creates one at the workspace's current base", async () => {
    const server = new BranchingServer();
    const ws = openOn(server, DEFAULT_BRANCH);
    await ws.checkout();

    const created = await ws.createBranch("second-edition");

    expect(created).toEqual({ name: "second-edition", head: await ws.baseVersion() });
    expect((await ws.branches()).map((b) => b.name).sort()).toEqual(["second-edition", DEFAULT_BRANCH].sort());
  });

  it("merges a branch's work since the fork, as one merge commit with a second parent", async () => {
    const server = new BranchingServer();
    const trunk = openOn(server, DEFAULT_BRANCH);
    await trunk.checkout();
    const fork = await trunk.baseVersion();
    await trunk.createBranch("second-edition");

    // Diverge: one commit on each side of the fork.
    server.commitAs(DEFAULT_BRANCH, [{ op: "trunk-edit" }]);
    const theirHead = server.commitAs("second-edition", [{ op: "branch-edit" }]);
    await trunk.update(); // trunk's workspace catches up to its own branch head

    const outcome = await trunk.mergeFrom("second-edition");

    expect(outcome.status).toBe("MERGED");
    const merge = server.commits.find((c) => c.mergedFrom !== undefined)!;
    expect(merge.mergedFrom).toBe(theirHead); // the second parent is the branch tip
    expect(merge.branch).toBe(DEFAULT_BRANCH); // …and it landed on the branch we merged into
  });

  it("still reports MERGED when the local catch-up fails after the commit landed", async () => {
    // The receipt is the server's confirmation. Reporting a failure because the *local* refresh failed would tell the
    // caller the opposite of the truth and invite them to merge the same branch twice.
    const server = new BranchingServer();
    const trunk = openOn(server, DEFAULT_BRANCH);
    await trunk.checkout();
    await trunk.createBranch("second-edition");
    const theirHead = server.commitAs("second-edition", [{ op: "branch-edit" }]);
    server.commitAs(DEFAULT_BRANCH, [{ op: "trunk-edit" }]);
    await trunk.update();

    let committed = false;
    const realGetChanges = server.getChanges.bind(server);
    server.getChanges = async (p: string, from: string, to: string) => {
      if (committed) throw new Error("network died right after the commit landed");
      return realGetChanges(p, from, to);
    };
    const realCommit = server.commit.bind(server);
    server.commit = async (...args: Parameters<BranchingServer["commit"]>) => {
      const receipt = await realCommit(...args);
      committed = true;
      return receipt;
    };

    const outcome = await trunk.mergeFrom("second-edition");

    expect(outcome.status).toBe("MERGED");
    expect(server.commits.find((c) => c.mergedFrom !== undefined)?.mergedFrom).toBe(theirHead); // it really landed
  });

  it("reports nothing to do when the other branch is already an ancestor", async () => {
    const server = new BranchingServer();
    const trunk = openOn(server, DEFAULT_BRANCH);
    await trunk.checkout();
    await trunk.createBranch("idle");
    server.commitAs(DEFAULT_BRANCH, [{ op: "trunk-edit" }]);
    await trunk.update();

    const outcome = await trunk.mergeFrom("idle");

    expect(outcome.status).toBe("UP_TO_DATE");
    expect(server.commits.filter((c) => c.mergedFrom !== undefined)).toHaveLength(0); // no empty merge commit
  });

  it("refuses to merge on top of uncommitted local edits", async () => {
    // A merge commit's change package comes from committed state on both sides. Landing one over un-pushed work would
    // either drop that work or commit it under a merge message — neither is something a caller could have meant.
    const server = new BranchingServer();
    const trunk = openOn(server, DEFAULT_BRANCH);
    await trunk.checkout();
    await trunk.createBranch("second-edition");
    server.commitAs("second-edition", [{ op: "branch-edit" }]);
    await trunk.edit([{ op: "mine", element: "e", feature: "f", value: "unsynced" }]);

    await expect(trunk.mergeFrom("second-edition")).rejects.toThrow(/uncommitted local edits/);
    expect(await trunk.hasPending()).toBe(true); // …and the work is still there
  });
});

/**
 * The capability guard, which is only interesting for endpoints that implement *some* of the branch surface.
 *
 * Every fake above implements all of it, which is exactly why the real defect went unseen: `requireBranching` demanded
 * `createBranch`, `branches` and `history` for **every** branching verb, and the production `RepositoryEndpoint` had no
 * `history` at all — so a browser could not create or list a branch either, against a server whose branch routes were
 * fine. The fakes were more capable than the real endpoint, so the guard only ever fired in production. These tests
 * pin the granularity: a verb may demand what it calls, and nothing more.
 */
describe("branch capability guard", () => {
  // Delegates explicitly rather than copying and deleting: `delete` removes only an own property, so a clone that
  // still has BranchingServer on its prototype chain keeps resolving `history` and the guard never fires.
  const withoutHistory = (server: BranchingServer): SyncEndpoint =>
    ({
      headOf: (p: string, b: string) => server.headOf(p, b),
      getChanges: (p: string, f: string, t: string) => server.getChanges(p, f, t),
      branches: () => server.branches(),
      createBranch: (p: string, n: string, f?: string) => server.createBranch(p, n, f),
      checkout: (p: string, b: string) => server.checkout(p, b),
      checkoutVersion: (p: string, v: string) => server.checkoutVersion(p, v),
      share: () => server.share(),
      commit: (...args: Parameters<BranchingServer["commit"]>) => server.commit(...args),
    }) as unknown as SyncEndpoint;

  function openWithout(server: BranchingServer): WorkspaceFacade {
    const host = new WorkspaceHost({
      bundle: new RebasingBundle(),
      store: new MemoryWorkspaceStore(),
      pendingLog: new MemoryPendingLogStore(),
      endpoint: withoutHistory(server),
      projectId: "proj",
      branch: DEFAULT_BRANCH,
    });
    const [app, engine] = loopback();
    serveEngine(engine, createWorkspaceHostEngine(host), {
      mutatingMethods: WORKSPACE_HOST_MUTATING_METHODS,
      workspaceId: "proj",
    });
    return workspaceFacade(new WorkspaceClient(app));
  }

  it("creates and lists branches against an endpoint that cannot serve history", async () => {
    const ws = openWithout(new BranchingServer());
    await ws.checkout();
    await expect(ws.createBranch("feature")).resolves.toMatchObject({ name: "feature" });
    expect((await ws.branches()).map((b) => b.name)).toContain("feature");
  });

  it("refuses only mergeFrom, and says which capability is missing", async () => {
    const server = new BranchingServer();
    const ws = openWithout(server);
    await ws.checkout();
    await ws.createBranch("feature");
    server.commitAs("feature", [{ op: "branch-edit" }]); // real work to merge, so this is not a trivial UP_TO_DATE
    await expect(ws.mergeFrom("feature")).rejects.toThrow(/does not support history, which mergeFrom needs/);
  });
});
