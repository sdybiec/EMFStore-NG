import { describe, expect, it } from "vitest";
import { DEFAULT_BRANCH, branchSlot } from "../src/branches.js";
import { BranchWorkspaces, type OpenBranch } from "../src/workspace/branch-workspaces.js";
import { loopback } from "../src/runtime/protocol.js";
import { serveEngine } from "../src/runtime/host.js";
import { WorkspaceClient } from "../src/runtime/client.js";
import { workspaceFacade } from "../src/runtime/facade.js";
import {
  WorkspaceHost,
  createWorkspaceHostEngine,
  WORKSPACE_HOST_MUTATING_METHODS,
  type ChangePackageBody,
  type SyncEndpoint,
  type WireLog,
} from "../src/runtime/workspace-host.js";
import type { CommitReceipt } from "../src/endpoint.js";
import { MemoryPendingLogStore } from "../src/pending/store.js";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { FakeBundle } from "./fake-engine.js";

/**
 * Holding more than one branch of a project open locally.
 *
 * The property that matters is **storage separation**. A `WorkspaceStore`'s default slot is the project id, so two
 * workspaces on two branches would write the same snapshot and the loser's uncommitted work would vanish with no
 * error at all. Everything else here is bookkeeping; that one is data loss.
 */

/** Enough of a server for two branches to be checked out and committed to independently. */
class TwoBranchServer implements SyncEndpoint {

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
  private readonly heads = new Map<string, string>([[DEFAULT_BRANCH, "v0"], ["feature", "v0"]]);
  private seq = 0;

  async headOf(_p: string, branch: string): Promise<string> {
    return this.heads.get(branch)!;
  }
  async getChanges(): Promise<unknown> {
    return [];
  }
  async checkout(_p: string, branch: string): Promise<{ project: unknown; version: string }> {
    return { project: { elements: [], branch }, version: this.heads.get(branch)! };
  }
  async checkoutVersion(_p: string, version: string): Promise<{ project: unknown; version: string }> {
    return { project: { elements: [] }, version };
  }
  async share(): Promise<{ version: string }> {
    return { version: "v0" };
  }
  async commit(_p: string, branch: string): Promise<CommitReceipt> {
    const version = `c${++this.seq}`;
    this.heads.set(branch, version);
    return { version, branch, sequence: this.seq };
  }
  async createBranch(_p: string, name: string, from?: string): Promise<{ name: string; head: string }> {
    const head = from ?? this.heads.get(DEFAULT_BRANCH)!;
    this.heads.set(name, head);
    return { name, head };
  }
  async branches(): Promise<Array<{ name: string; head: string }>> {
    return [...this.heads].map(([name, head]) => ({ name, head }));
  }
  async history(): Promise<Array<{ id: string }>> {
    return [{ id: "v0" }];
  }
}

/**
 * Builds the `openOn` an app would write: one shared `WorkspaceStore` (as a browser has), a pending log per branch,
 * and — the part under test — the supplied `slot` threaded into the host.
 *
 * `honourSlot: false` reproduces the mistake this exists to prevent, so the collision test asserts against a real
 * failure mode rather than a hypothetical one.
 */
function appOpener(server: SyncEndpoint, store: MemoryWorkspaceStore, options: { honourSlot?: boolean } = {}) {
  const disposed: string[] = [];
  const opener = async ({ projectId, branch, slot }: { projectId: string; branch: string; slot: string }): Promise<OpenBranch> => {
    const host = new WorkspaceHost({
      bundle: new FakeBundle(),
      store,
      pendingLog: new MemoryPendingLogStore(),
      endpoint: server,
      projectId,
      branch,
      ...(options.honourSlot === false ? {} : { slot }),
    });
    const [app, engine] = loopback();
    serveEngine(engine, createWorkspaceHostEngine(host), {
      mutatingMethods: WORKSPACE_HOST_MUTATING_METHODS,
      workspaceId: slot,
    });
    const client = new WorkspaceClient(app);
    return { facade: workspaceFacade(client), dispose: () => disposed.push(branch) };
  };
  return { opener, disposed };
}

describe("branchSlot", () => {
  it("leaves the default branch on the bare project id, so nothing existing has to migrate", () => {
    expect(branchSlot("proj", DEFAULT_BRANCH)).toBe("proj");
  });

  it("gives any other branch its own slot", () => {
    expect(branchSlot("proj", "feature")).toBe("proj@feature");
    expect(branchSlot("proj", "feature")).not.toBe(branchSlot("proj", "other"));
  });
});

describe("BranchWorkspaces", () => {
  it("keeps two branches' uncommitted work separate", async () => {
    // The reason the helper exists. Both workspaces share one store, as they would in a browser.
    const store = new MemoryWorkspaceStore();
    const { opener } = appOpener(new TwoBranchServer(), store);
    const branches = new BranchWorkspaces({ projectId: "proj", openOn: opener });

    const trunk = await branches.current();
    await trunk.checkout();
    await trunk.edit([{ op: "trunk-edit" }]);

    const feature = await branches.switchTo("feature");
    await feature.checkout();
    await feature.edit([{ op: "feature-edit" }]);

    // Each branch sees only its own edit…
    expect(await trunk.pending()).toEqual([{ op: "trunk-edit" }]);
    expect(await feature.pending()).toEqual([{ op: "feature-edit" }]);
    // …and switching back finds the parked work still there.
    const backOnTrunk = await branches.switchTo(DEFAULT_BRANCH);
    expect(await backOnTrunk.hasPending()).toBe(true);
    expect(await backOnTrunk.pending()).toEqual([{ op: "trunk-edit" }]);
  });

  it("an opener that ignores the slot silently gives one branch the other's state — the loss this prevents", async () => {
    // Fault injection for the guarantee above, and the symptom is nastier than a clobbered write. `checkout`
    // *recovers* when a snapshot already exists, so with one shared slot the second branch does not overwrite the
    // first — it adopts the first's state and believes it is its own. The workspace reports the branch you asked
    // for while holding another branch's base, which no error will ever tell you.
    const store = new MemoryWorkspaceStore();
    const collided = new BranchWorkspaces({
      projectId: "proj",
      openOn: appOpener(new TwoBranchServer(), store, { honourSlot: false }).opener,
    });
    await (await collided.current()).checkout();
    const feature = await collided.switchTo("feature");
    await feature.checkout();

    const asFeatureSeesIt = (await feature.project()) as { base?: { branch?: string } };
    expect(asFeatureSeesIt.base?.branch).toBe(DEFAULT_BRANCH); // on "feature", holding trunk's state
    expect(await store.readSnapshot("proj@feature")).toBeNull(); // nothing ever wrote a per-branch slot

    // The same sequence with the slot honoured: two slots, each holding its own branch's state.
    const kept = new MemoryWorkspaceStore();
    const ok = new BranchWorkspaces({ projectId: "proj", openOn: appOpener(new TwoBranchServer(), kept).opener });
    await (await ok.current()).checkout();
    const separateFeature = await ok.switchTo("feature");
    await separateFeature.checkout();

    expect(((await separateFeature.project()) as { base?: { branch?: string } }).base?.branch).toBe("feature");
    expect(await kept.readSnapshot("proj")).not.toBeNull();
    expect(await kept.readSnapshot("proj@feature")).not.toBeNull();
  });

  it("reuses one workspace per branch rather than opening a second on the same slot", async () => {
    let opens = 0;
    const store = new MemoryWorkspaceStore();
    const { opener } = appOpener(new TwoBranchServer(), store);
    const branches = new BranchWorkspaces({
      projectId: "proj",
      openOn: async (ctx) => {
        opens += 1;
        return opener(ctx);
      },
    });

    const a = await branches.on("feature");
    const b = await branches.on("feature");
    const c = await branches.switchTo("feature");

    expect(opens).toBe(1);
    expect(b).toBe(a);
    expect(c).toBe(a);
  });

  it("opens a branch once even when two callers race", async () => {
    // Two live workspaces on one slot is the collision the whole design avoids, so the second opener's result is
    // disposed rather than kept.
    let opens = 0;
    const store = new MemoryWorkspaceStore();
    const { opener, disposed } = appOpener(new TwoBranchServer(), store);
    const branches = new BranchWorkspaces({
      projectId: "proj",
      openOn: async (ctx) => {
        opens += 1;
        await new Promise((r) => setTimeout(r, 0)); // both callers get past the cache check
        return opener(ctx);
      },
    });

    const [a, b] = await Promise.all([branches.on("feature"), branches.on("feature")]);

    expect(opens).toBe(2); // both really tried
    expect(b).toBe(a); // …but one workspace survives
    expect(disposed).toEqual(["feature"]); // and the loser was released, not leaked
  });

  it("reports which parked branches still hold unsynced work", async () => {
    const store = new MemoryWorkspaceStore();
    const { opener } = appOpener(new TwoBranchServer(), store);
    const branches = new BranchWorkspaces({ projectId: "proj", openOn: opener });
    const trunk = await branches.current();
    await trunk.checkout();
    const feature = await branches.switchTo("feature");
    await feature.checkout();
    await feature.edit([{ op: "feature-edit" }]);

    expect(await branches.unsyncedBranches()).toEqual(["feature"]);
    await branches.switchTo(DEFAULT_BRANCH);
    expect(await branches.unsyncedBranches()).toEqual(["feature"]); // still parked, still visible
  });

  it("branches from here and switches in one gesture", async () => {
    const server = new TwoBranchServer();
    const store = new MemoryWorkspaceStore();
    const { opener } = appOpener(server, store);
    const branches = new BranchWorkspaces({ projectId: "proj", openOn: opener });
    await (await branches.current()).checkout();

    const { created } = await branches.branchFromHere("third-edition");

    expect(created.name).toBe("third-edition");
    expect(branches.branch).toBe("third-edition");
    expect((await server.branches()).map((b) => b.name)).toContain("third-edition");
  });

  it("refuses to close the branch in use, and releases the others", async () => {
    const store = new MemoryWorkspaceStore();
    const { opener, disposed } = appOpener(new TwoBranchServer(), store);
    const branches = new BranchWorkspaces({ projectId: "proj", openOn: opener });
    await branches.current();
    await branches.on("feature");

    expect(() => branches.close(DEFAULT_BRANCH)).toThrow(/cannot close the current branch/);
    branches.close("feature");
    expect(disposed).toEqual(["feature"]);
    expect(branches.opened()).toEqual([DEFAULT_BRANCH]);

    branches.closeAll();
    expect(branches.opened()).toEqual([]);
  });

  it("rejects a branch name that would corrupt a slot or a URL", async () => {
    const store = new MemoryWorkspaceStore();
    const { opener } = appOpener(new TwoBranchServer(), store);
    const branches = new BranchWorkspaces({ projectId: "proj", openOn: opener });

    await expect(branches.on("a/b")).rejects.toThrow(/not a usable branch name/);
  });
});
