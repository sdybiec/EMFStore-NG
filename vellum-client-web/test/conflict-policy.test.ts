import { describe, expect, it, vi } from "vitest";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { SettingsStore } from "../src/workspace/settings.js";
import { ConflictPolicyStore, DEFAULT_MERGE_POLICY } from "../src/workspace/conflict-policy.js";

const open = (fallback?: string) =>
  new ConflictPolicyStore(new SettingsStore(new MemoryWorkspaceStore()), fallback);

describe("ConflictPolicyStore", () => {
  it("inherits the workspace default until an override is set", async () => {
    const store = open();
    expect(await store.defaultPolicy()).toBe(DEFAULT_MERGE_POLICY);
    expect(await store.policyFor("p")).toBe(DEFAULT_MERGE_POLICY);
    expect(await store.hasOverride("p")).toBe(false);

    await store.setPolicy("p", "PreferIncoming");
    expect(await store.policyFor("p")).toBe("PreferIncoming");
    expect(await store.hasOverride("p")).toBe(true);
    expect(await store.policyFor("other")).toBe(DEFAULT_MERGE_POLICY); // scoped to p
  });

  it("clearOverride returns the project to the default", async () => {
    const store = open();
    await store.setPolicy("p", "AbortOnHardConflict");
    await store.clearOverride("p");
    expect(await store.hasOverride("p")).toBe(false);
    expect(await store.policyFor("p")).toBe(DEFAULT_MERGE_POLICY);
  });

  it("setDefaultPolicy moves every inheriting project's effective policy", async () => {
    const store = open("PreferLocal");
    await store.setPolicy("pinned", "AbortOnHardConflict"); // has an override — unaffected by the default move
    await store.setDefaultPolicy("PreferIncoming");
    expect(await store.defaultPolicy()).toBe("PreferIncoming");
    expect(await store.policyFor("inherits")).toBe("PreferIncoming");
    expect(await store.policyFor("pinned")).toBe("AbortOnHardConflict");
  });

  it("overrides() snapshots the explicit overrides only", async () => {
    const store = open();
    await store.setPolicy("a", "PreferIncoming");
    await store.setPolicy("b", "AbortOnHardConflict");
    await store.setDefaultPolicy("PreferLocal");
    expect(await store.overrides()).toEqual({ a: "PreferIncoming", b: "AbortOnHardConflict" });
  });

  describe("listeners fire on effective-policy changes", () => {
    it("fires for an override that changes the effective policy, and not for a no-op set", async () => {
      const store = open("PreferLocal");
      const seen: Array<[string | null, string]> = [];
      store.subscribe((projectId, policy) => seen.push([projectId, policy]));

      await store.setPolicy("p", "PreferIncoming"); // effective PreferLocal → PreferIncoming: fires
      await store.setPolicy("p", "PreferIncoming"); // unchanged: no fire
      expect(seen).toEqual([["p", "PreferIncoming"]]);
    });

    it("fires with a null projectId when the default moves, and unsubscribe stops it", async () => {
      const store = open("PreferLocal");
      const listener = vi.fn();
      const off = store.subscribe(listener);

      await store.setDefaultPolicy("PreferIncoming");
      expect(listener).toHaveBeenCalledWith(null, "PreferIncoming");

      await store.setDefaultPolicy("PreferIncoming"); // unchanged: no fire
      expect(listener).toHaveBeenCalledTimes(1);

      off();
      await store.setDefaultPolicy("AbortOnHardConflict");
      expect(listener).toHaveBeenCalledTimes(1); // unsubscribed
    });

    it("clearOverride fires only when the effective policy actually changes", async () => {
      const store = open("PreferLocal");
      const seen: Array<[string | null, string]> = [];
      store.subscribe((projectId, policy) => seen.push([projectId, policy]));

      await store.setPolicy("same", "PreferLocal"); // effective already PreferLocal → no fire
      await store.clearOverride("same"); // override was PreferLocal, default PreferLocal → no fire
      expect(seen).toEqual([]);
    });
  });

  it("persists across a fresh store over the same backing (survives a reload)", async () => {
    const backing = new MemoryWorkspaceStore();
    const first = new ConflictPolicyStore(new SettingsStore(backing));
    await first.setDefaultPolicy("PreferIncoming");
    await first.setPolicy("p", "AbortOnHardConflict");

    const reloaded = new ConflictPolicyStore(new SettingsStore(backing));
    expect(await reloaded.defaultPolicy()).toBe("PreferIncoming");
    expect(await reloaded.policyFor("p")).toBe("AbortOnHardConflict");
    expect(await reloaded.policyFor("fresh")).toBe("PreferIncoming");
  });

  it("honors a custom fallback default", async () => {
    const store = open("AbortOnHardConflict");
    expect(await store.policyFor("p")).toBe("AbortOnHardConflict");
  });
});
