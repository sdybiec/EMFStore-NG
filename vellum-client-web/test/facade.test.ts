import { describe, expect, it } from "vitest";
import { WorkspaceFacade, workspaceFacade, forgetAllWorkspaces, type WorkspaceRpc } from "../src/runtime/facade.js";
import type { UpdateOutcome, CommitOutcome } from "../src/runtime/workspace-host.js";
import { WorkspaceRegistry } from "../src/workspace/registry.js";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";

/** Records each RPC call and replies from a per-method script. */
class FakeRpc implements WorkspaceRpc {
  calls: Array<{ method: string; args: unknown[] }> = [];
  constructor(private readonly replies: Record<string, unknown | ((args: unknown[]) => unknown)> = {}) {}
  call<T>(method: string, ...args: unknown[]): Promise<T> {
    this.calls.push({ method, args });
    const reply = this.replies[method];
    const value = typeof reply === "function" ? (reply as (a: unknown[]) => unknown)(args) : reply;
    return Promise.resolve(value as T);
  }
}

describe("WorkspaceFacade", () => {
  it("open passes only the provided args (recover vs explicit base)", async () => {
    const rpc = new FakeRpc();
    const ws = new WorkspaceFacade(rpc);
    await ws.open();
    await ws.open({ elements: [] });
    await ws.open({ elements: [] }, "v3");
    expect(rpc.calls).toEqual([
      { method: "open", args: [] }, // reopen/recover
      { method: "open", args: [{ elements: [] }] }, // initial base, default version
      { method: "open", args: [{ elements: [] }, "v3"] }, // initial base + version
    ]);
  });

  it("maps the SDK verbs onto the engine's RPC methods", async () => {
    const rpc = new FakeRpc({
      record: undefined,
      update: { status: "UP_TO_DATE", version: "v9" },
      commit: { status: "COMMITTED", version: "v10" },
      project: { elements: [{ id: "book" }] },
      pending: [{ op: "attribute" }],
      baseVersion: "v9",
      hasPending: true,
    });
    const ws = new WorkspaceFacade(rpc);

    await ws.edit([{ op: "a" }]); // WorkspaceSdk.edit → engine `record`
    expect(await ws.update()).toEqual({ status: "UP_TO_DATE", version: "v9" });
    expect(await ws.commit("msg")).toEqual({ status: "COMMITTED", version: "v10" });
    expect(await ws.project()).toEqual({ elements: [{ id: "book" }] });
    expect(await ws.pending()).toEqual([{ op: "attribute" }]);
    expect(await ws.baseVersion()).toBe("v9");
    expect(await ws.hasPending()).toBe(true);

    expect(rpc.calls.map((c) => c.method)).toEqual([
      "record",
      "update",
      "commit",
      "project",
      "pending",
      "baseVersion",
      "hasPending",
    ]);
    expect(rpc.calls[0]!.args).toEqual([[{ op: "a" }]]);
    expect(rpc.calls[1]!.args).toEqual(["PreferLocal"]); // default policy
  });

  it("checkout delegates to the engine's checkout verb", async () => {
    const rpc = new FakeRpc({ checkout: undefined });
    await new WorkspaceFacade(rpc).checkout();
    expect(rpc.calls).toEqual([{ method: "checkout", args: [] }]);
  });

  it("checkoutVersion and forget delegate to the engine verbs", async () => {
    const rpc = new FakeRpc({ checkoutVersion: { version: "v3" }, forget: undefined });
    const ws = new WorkspaceFacade(rpc);
    expect(await ws.checkoutVersion("v3")).toEqual({ version: "v3" });
    await ws.forget();
    expect(rpc.calls).toEqual([
      { method: "checkoutVersion", args: ["v3"] },
      { method: "forget", args: [] },
    ]);
  });

  it("share passes the initial state, and the message only when given", async () => {
    const rpc = new FakeRpc({ share: { version: "v1" } });
    const ws = new WorkspaceFacade(rpc);
    expect(await ws.share({ elements: [] })).toEqual({ version: "v1" });
    await ws.share({ elements: [] }, "seed it");
    expect(rpc.calls).toEqual([
      { method: "share", args: [{ elements: [] }] }, // no message → not passed (engine defaults it)
      { method: "share", args: [{ elements: [] }, "seed it"] },
    ]);
  });

  it("update passes an explicit policy through", async () => {
    const rpc = new FakeRpc({ update: { status: "UP_TO_DATE", version: "v1" } });
    await new WorkspaceFacade(rpc).update("PreferIncoming");
    expect(rpc.calls[0]).toEqual({ method: "update", args: ["PreferIncoming"] });
  });

  it("previewUpdate delegates with a default policy", async () => {
    const rpc = new FakeRpc({ previewUpdate: { status: "ABORTED", version: "v3", decisionCount: 1, conflicts: [] } });
    const ws = new WorkspaceFacade(rpc);
    expect(await ws.previewUpdate()).toMatchObject({ status: "ABORTED", version: "v3" });
    await ws.previewUpdate("PreferIncoming");
    expect(rpc.calls.map((c) => [c.method, ...c.args])).toEqual([
      ["previewUpdate", "PreferLocal"],
      ["previewUpdate", "PreferIncoming"],
    ]);
  });

  it("conflicts reads the inbox, and resolve passes the policy (default PreferLocal)", async () => {
    const rpc = new FakeRpc({
      conflicts: [{ local: [{ op: "l" }], incoming: [{ op: "i" }] }],
      resolve: { status: "MERGED", version: "v2", decisionCount: 1, mergedProject: {}, mergedPending: [] },
    });
    const ws = new WorkspaceFacade(rpc);
    expect(await ws.conflicts()).toEqual([{ local: [{ op: "l" }], incoming: [{ op: "i" }] }]);
    expect(await ws.resolve()).toMatchObject({ status: "MERGED", version: "v2" });
    await ws.resolve("PreferIncoming");
    expect(rpc.calls.map((c) => [c.method, ...c.args])).toEqual([
      ["conflicts"],
      ["resolve", "PreferLocal"], // default
      ["resolve", "PreferIncoming"],
    ]);
  });

  describe("sync (update-then-commit)", () => {
    it("commits after a clean update (UP_TO_DATE)", async () => {
      const rpc = new FakeRpc({
        update: { status: "UP_TO_DATE", version: "v5" } satisfies UpdateOutcome,
        commit: { status: "COMMITTED", version: "v6" } satisfies CommitOutcome,
      });
      const out = await new WorkspaceFacade(rpc).sync("ship it");
      expect(out).toEqual({
        phase: "commit",
        update: { status: "UP_TO_DATE", version: "v5" },
        commit: { status: "COMMITTED", version: "v6" },
      });
      expect(rpc.calls.map((c) => c.method)).toEqual(["update", "commit"]);
      expect(rpc.calls[1]!.args).toEqual(["ship it"]);
    });

    it("commits after a clean merge (MERGED)", async () => {
      const rpc = new FakeRpc({
        update: { status: "MERGED", version: "v7", decisionCount: 2, mergedProject: {}, mergedPending: [] },
        commit: { status: "COMMITTED", version: "v8" },
      });
      const out = await new WorkspaceFacade(rpc).sync("merge+commit");
      expect(out.phase).toBe("commit");
      expect(rpc.calls.map((c) => c.method)).toEqual(["update", "commit"]);
    });

    it("stops before committing when the update did not reconcile (conflict/abort)", async () => {
      const rpc = new FakeRpc({
        update: { status: "ABORTED", version: "v7", decisionCount: 1, mergedProject: {}, mergedPending: [] },
        commit: { status: "COMMITTED", version: "vX" },
      });
      const out = await new WorkspaceFacade(rpc).sync("should not commit");
      expect(out.phase).toBe("update");
      expect(rpc.calls.map((c) => c.method)).toEqual(["update"]); // no commit
    });
  });

  it("dir fetches project() once and wraps it in a navigator", async () => {
    const project = {
      elements: [
        { id: "shelf", type: "Shelf", references: { books: ["book"] } },
        { id: "book", type: "Book", references: {} },
      ],
    };
    const rpc = new FakeRpc({ project });
    const dir = await new WorkspaceFacade(rpc).dir();
    expect(rpc.calls).toEqual([{ method: "project", args: [] }]);
    expect(dir.roots()).toEqual(["shelf"]);
    expect(dir.children("shelf")).toEqual(["book"]);
  });

  it("workspaceFacade() wraps an rpc channel", async () => {
    const rpc = new FakeRpc({ baseVersion: "v0" });
    const ws = workspaceFacade(rpc);
    expect(ws).toBeInstanceOf(WorkspaceFacade);
    expect(await ws.baseVersion()).toBe("v0");
  });

  describe("admin — revert / atomic forget (ADR 0016)", () => {
    it("revert delegates to the engine's revert verb", async () => {
      const rpc = new FakeRpc({ revert: undefined });
      await new WorkspaceFacade(rpc).revert();
      expect(rpc.calls).toEqual([{ method: "revert", args: [] }]);
    });

    it("forget is worker-only without a context (unchanged behaviour)", async () => {
      const rpc = new FakeRpc({ forget: undefined });
      await new WorkspaceFacade(rpc).forget();
      expect(rpc.calls).toEqual([{ method: "forget", args: [] }]);
    });

    it("atomic forget also removes the project's registry entry, leaving the others", async () => {
      const rpc = new FakeRpc({ forget: undefined });
      const registry = new WorkspaceRegistry(new MemoryWorkspaceStore());
      await registry.register({ projectId: "p", baseVersion: "v1" });
      await registry.register({ projectId: "q", baseVersion: "v2" });

      await new WorkspaceFacade(rpc, { registry, projectId: "p" }).forget();

      expect(rpc.calls).toEqual([{ method: "forget", args: [] }]); // the worker forget still ran
      expect((await registry.list()).map((e) => e.projectId)).toEqual(["q"]); // p swept, q untouched
    });

    it("forgetAllWorkspaces forgets each project and clears the catalog", async () => {
      const registry = new WorkspaceRegistry(new MemoryWorkspaceStore());
      await registry.register({ projectId: "p", baseVersion: "v1" });
      await registry.register({ projectId: "q", baseVersion: "v2" });

      const forgotten: string[] = [];
      const ids = await forgetAllWorkspaces(registry, async (projectId) => {
        forgotten.push(projectId);
      });

      expect(ids).toEqual(["p", "q"]);
      expect(forgotten).toEqual(["p", "q"]);
      expect(await registry.list()).toEqual([]);
    });

    it("forgetAllWorkspaces aborts the sweep on a failed forget, leaving the rest to retry", async () => {
      const registry = new WorkspaceRegistry(new MemoryWorkspaceStore());
      await registry.register({ projectId: "p", baseVersion: "v1" });
      await registry.register({ projectId: "q", baseVersion: "v2" });

      await expect(
        forgetAllWorkspaces(registry, async (projectId) => {
          if (projectId === "q") throw new Error("worker gone");
        }),
      ).rejects.toThrow("worker gone");

      // p was forgotten before q failed; q remains for a retry.
      expect((await registry.list()).map((e) => e.projectId)).toEqual(["q"]);
    });
  });
});
