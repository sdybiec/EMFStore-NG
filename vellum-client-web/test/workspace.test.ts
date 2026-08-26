import { IDBFactory } from "fake-indexeddb";
import { describe, expect, it } from "vitest";
import { MemoryWorkspaceStore, type WorkspaceStore } from "../src/workspace/store.js";
import { IndexedDbWorkspaceStore } from "../src/workspace/indexeddb.js";

const bytes = (...values: number[]) => Uint8Array.from(values);
const arr = (u: Uint8Array | null) => (u === null ? null : Array.from(u));

/** The shared contract both implementations must satisfy — run against each. */
function workspaceStoreContract(name: string, openStore: () => Promise<WorkspaceStore>) {
  describe(name, () => {
    it("returns null for an unwritten registry and round-trips a written one", async () => {
      const store = await openStore();
      expect(await store.loadRegistry()).toBeNull();
      await store.saveRegistry(bytes(1, 2, 3));
      expect(arr(await store.loadRegistry())).toEqual([1, 2, 3]);
      await store.saveRegistry(bytes(9)); // replaces
      expect(arr(await store.loadRegistry())).toEqual([9]);
      store.close();
    });

    it("round-trips snapshots by slot key and isolates keys", async () => {
      const store = await openStore();
      const slotA = store.projectSlot("proj-a");
      const slotB = store.projectSlot("proj-b");
      expect(await store.readSnapshot(slotA)).toBeNull();
      await store.writeSnapshot(slotA, bytes(10, 11));
      await store.writeSnapshot(slotB, bytes(20));
      expect(arr(await store.readSnapshot(slotA))).toEqual([10, 11]);
      expect(arr(await store.readSnapshot(slotB))).toEqual([20]);
      store.close();
    });

    it("deletes a project's snapshot and is a no-op when absent", async () => {
      const store = await openStore();
      const slot = store.projectSlot("proj");
      await store.writeSnapshot(slot, bytes(1));
      await store.deleteProject(slot);
      expect(await store.readSnapshot(slot)).toBeNull();
      await store.deleteProject(slot); // absent → safe no-op
      store.close();
    });

    it("persists a detached copy — mutating the written buffer does not change the store", async () => {
      const store = await openStore();
      const original = bytes(1, 2, 3);
      await store.saveRegistry(original);
      original[0] = 99;
      expect(arr(await store.loadRegistry())).toEqual([1, 2, 3]);
      store.close();
    });

    it("returns null for unwritten settings and round-trips a written settings blob (separate from the registry)", async () => {
      const store = await openStore();
      expect(await store.loadSettings()).toBeNull();
      await store.saveRegistry(bytes(1, 1));
      await store.saveSettings(bytes(5, 6, 7));
      expect(arr(await store.loadSettings())).toEqual([5, 6, 7]);
      expect(arr(await store.loadRegistry())).toEqual([1, 1]); // the settings blob does not clobber the registry
      store.close();
    });

    it("reset wipes the registry, settings, and every snapshot, leaving the store usable", async () => {
      const store = await openStore();
      await store.saveRegistry(bytes(9, 9));
      await store.saveSettings(bytes(8));
      await store.writeSnapshot(store.projectSlot("a"), bytes(1));
      await store.writeSnapshot(store.projectSlot("b"), bytes(2, 2));

      await store.reset();

      expect(await store.loadRegistry()).toBeNull();
      expect(await store.loadSettings()).toBeNull();
      expect(await store.readSnapshot(store.projectSlot("a"))).toBeNull();
      expect(await store.readSnapshot(store.projectSlot("b"))).toBeNull();
      // still usable after the wipe
      await store.saveRegistry(bytes(3));
      expect(arr(await store.loadRegistry())).toEqual([3]);
      store.close();
    });
  });
}

workspaceStoreContract("MemoryWorkspaceStore", async () => new MemoryWorkspaceStore());

// A fresh in-process IndexedDB per store, so tests don't collide.
let dbSeq = 0;
workspaceStoreContract("IndexedDbWorkspaceStore", () =>
  IndexedDbWorkspaceStore.open(`ws-test-${dbSeq++}`, { factory: new IDBFactory() }),
);

describe("IndexedDbWorkspaceStore persistence", () => {
  it("survives a reopen of the same database (the reload path)", async () => {
    const factory = new IDBFactory();
    const first = await IndexedDbWorkspaceStore.open("ws-reopen", { factory });
    await first.saveRegistry(bytes(7, 7, 7));
    await first.writeSnapshot(first.projectSlot("proj"), bytes(4, 2));
    first.close();

    const reopened = await IndexedDbWorkspaceStore.open("ws-reopen", { factory });
    expect(arr(await reopened.loadRegistry())).toEqual([7, 7, 7]);
    expect(arr(await reopened.readSnapshot(reopened.projectSlot("proj")))).toEqual([4, 2]);
    reopened.close();
  });
});

describe("MemoryWorkspaceStore lifecycle", () => {
  it("blocks writes after close", async () => {
    const store = new MemoryWorkspaceStore();
    store.close();
    expect(store.isOpen()).toBe(false);
    await expect(store.saveRegistry(bytes(1))).rejects.toThrow();
  });
});
