import { describe, expect, it, vi } from "vitest";
import { WorkspaceAdmin, workspaceAdmin } from "../src/admin/workspace-admin.js";
import { WorkspaceFacade, type WorkspaceRpc } from "../src/runtime/facade.js";
import { WorkspaceRegistry } from "../src/workspace/registry.js";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { ConnectivityMonitor } from "../src/net/connectivity.js";
import { MemorySessionStore } from "../src/auth/session.js";

/** Records each RPC call and replies from a per-method script (mirrors the facade test's fake). */
class FakeRpc implements WorkspaceRpc {
  calls: Array<{ method: string; args: unknown[] }> = [];
  constructor(private readonly replies: Record<string, unknown> = {}) {}
  call<T>(method: string, ...args: unknown[]): Promise<T> {
    this.calls.push({ method, args });
    return Promise.resolve(this.replies[method] as T);
  }
}

/** A registry + store seeded with two projects and their snapshots/settings, plus a facade factory per project. */
async function setup() {
  const store = new MemoryWorkspaceStore();
  const registry = new WorkspaceRegistry(store);
  await store.writeSnapshot(store.projectSlot("alpha"), Uint8Array.from([1, 2, 3]));
  await store.writeSnapshot(store.projectSlot("beta"), Uint8Array.from([4]));
  await registry.register({ projectId: "alpha", baseVersion: "v1" });
  await registry.register({ projectId: "beta", baseVersion: "v2" });

  const rpcs = new Map<string, FakeRpc>();
  const facadeFor = (projectId: string): WorkspaceFacade => {
    let rpc = rpcs.get(projectId);
    if (!rpc) {
      rpc = new FakeRpc({
        revert: undefined,
        forget: undefined,
        hasPending: projectId === "alpha", // alpha is dirty
        usage: { projectId, baseVersion: "v1", pendingOps: 2, pendingBytes: 20, snapshotBytes: 3, hasPending: true },
        pendingCommit: projectId === "alpha" ? { token: "tok-1", baseVersion: "v1", pendingOperations: 2 } : null,
        clearStuckCommit: projectId === "alpha",
      });
      rpcs.set(projectId, rpc);
    }
    return new WorkspaceFacade(rpc);
  };
  return { store, registry, facadeFor, rpcs };
}

describe("WorkspaceAdmin", () => {
  it("constructs default settings / conflict-policy / connectivity when not supplied", () => {
    const admin = new WorkspaceAdmin({
      registry: new WorkspaceRegistry(new MemoryWorkspaceStore()),
      store: new MemoryWorkspaceStore(),
      facadeFor: () => new WorkspaceFacade(new FakeRpc()),
    });
    expect(admin.settings).toBeDefined();
    expect(admin.conflictPolicy).toBeDefined();
    expect(admin.connectivity.state()).toBe("online");
  });

  it("lists projects and reports per-project + aggregate usage", async () => {
    const { store, registry, facadeFor } = await setup();
    const admin = workspaceAdmin({ registry, store, facadeFor });

    expect((await admin.list()).map((e) => e.projectId)).toEqual(["alpha", "beta"]);
    expect(await admin.hasUnsyncedWork("alpha")).toBe(true);
    expect(await admin.hasUnsyncedWork("beta")).toBe(false);
    expect(await admin.hasAnyUnsyncedWork()).toBe(true);

    const report = await admin.usage();
    expect(report.projectCount).toBe(2);
    expect(report.snapshotBytes).toBe(4); // 3 + 1
    expect((await admin.usageOf("beta")).projectId).toBe("beta");
  });

  it("revert delegates to the project's facade", async () => {
    const { store, registry, facadeFor, rpcs } = await setup();
    await workspaceAdmin({ registry, store, facadeFor }).revert("alpha");
    expect(rpcs.get("alpha")!.calls.map((c) => c.method)).toContain("revert");
  });

  it("surfaces and clears an in-flight commit (FO-3)", async () => {
    const { store, registry, facadeFor } = await setup();
    const admin = workspaceAdmin({ registry, store, facadeFor });
    expect(await admin.pendingCommit("alpha")).toEqual({ token: "tok-1", baseVersion: "v1", pendingOperations: 2 });
    expect(await admin.pendingCommit("beta")).toBeNull();
    expect(await admin.clearStuckCommit("alpha")).toBe(true);
  });

  it("forget is atomic — worker forget plus the registry entry", async () => {
    const { store, registry, facadeFor, rpcs } = await setup();
    const admin = workspaceAdmin({ registry, store, facadeFor });
    await admin.forget("alpha");
    expect(rpcs.get("alpha")!.calls.map((c) => c.method)).toContain("forget");
    expect((await registry.list()).map((e) => e.projectId)).toEqual(["beta"]); // alpha swept
  });

  it("forgetAll forgets each project and empties the catalog", async () => {
    const { store, registry, facadeFor } = await setup();
    const admin = workspaceAdmin({ registry, store, facadeFor });
    expect((await admin.forgetAll()).sort()).toEqual(["alpha", "beta"]);
    expect(await registry.list()).toEqual([]);
  });

  it("reset forgets everything, wipes the store, and clears caches (with an optional sign-out)", async () => {
    const { store, registry, facadeFor } = await setup();
    const clearCaches = vi.fn(async () => {});
    const client = { logout: vi.fn(async () => {}) };
    const sessionStore = new MemorySessionStore();
    await sessionStore.save({ sessionId: "s" });
    const admin = workspaceAdmin({ registry, store, facadeFor, clearCaches, client, sessionStore });

    const forgotten = await admin.reset({ signOut: true });

    expect(forgotten.sort()).toEqual(["alpha", "beta"]);
    expect(await store.loadRegistry()).toBeNull(); // store wiped
    expect(await store.readSnapshot(store.projectSlot("alpha"))).toBeNull();
    expect(clearCaches).toHaveBeenCalled();
    expect(client.logout).toHaveBeenCalled();
    expect(await sessionStore.load()).toBeNull(); // session cleared
  });

  it("signOut logs out and clears the session, and purge also resets the workspace", async () => {
    const { store, registry, facadeFor } = await setup();
    const client = { logout: vi.fn(async () => {}) };
    const sessionStore = new MemorySessionStore();
    await sessionStore.save({ sessionId: "s" });
    const admin = workspaceAdmin({ registry, store, facadeFor, client, sessionStore, clearCaches: async () => {} });

    await admin.signOut({ purge: true });
    expect(client.logout).toHaveBeenCalled();
    expect(await sessionStore.load()).toBeNull();
    expect(await registry.list()).toEqual([]); // purged
  });

  it("exposes the persisted conflict policy and settings, and connectivity events", async () => {
    const { store, registry, facadeFor } = await setup();
    const connectivity = new ConnectivityMonitor();
    const admin = workspaceAdmin({ registry, store, facadeFor, connectivity });

    await admin.conflictPolicy.setPolicy("alpha", "PreferIncoming");
    expect(await admin.conflictPolicy.policyFor("alpha")).toBe("PreferIncoming");
    await admin.settings.set("theme", "dark");
    expect(await admin.settings.get("theme")).toBe("dark");

    const seen: string[] = [];
    const off = admin.onConnectivityChange((s) => seen.push(s));
    connectivity.reportUnreachable();
    off();
    connectivity.reportReachable();
    expect(seen).toEqual(["offline"]); // unsubscribed before the second change
  });
});
