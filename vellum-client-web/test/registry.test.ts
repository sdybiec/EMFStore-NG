import { describe, expect, it } from "vitest";
import { WorkspaceRegistry } from "../src/workspace/registry.js";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { DEFAULT_BRANCH } from "../src/branches.js";

function registry(): { reg: WorkspaceRegistry; store: MemoryWorkspaceStore } {
  const store = new MemoryWorkspaceStore();
  return { reg: new WorkspaceRegistry(store), store };
}

describe("WorkspaceRegistry", () => {
  it("starts empty", async () => {
    const { reg } = registry();
    expect(await reg.list()).toEqual([]);
    expect(await reg.get("p")).toBeNull();
    expect(await reg.has("p")).toBe(false);
  });

  it("registers, lists, and gets entries (branch defaults to the server default)", async () => {
    const { reg } = registry();
    await reg.register({ projectId: "book", baseVersion: "v1", name: "The Book" });
    await reg.register({ projectId: "notes", branch: "trunk", baseVersion: "v9" });

    expect(await reg.list()).toEqual([
      { projectId: "book", branch: DEFAULT_BRANCH, baseVersion: "v1", name: "The Book" },
      { projectId: "notes", branch: "trunk", baseVersion: "v9" },
    ]);
    expect(await reg.get("notes")).toEqual({ projectId: "notes", branch: "trunk", baseVersion: "v9" });
    expect(await reg.has("book")).toBe(true);
  });

  it("register upserts by projectId (refreshes baseVersion, keeps order)", async () => {
    const { reg } = registry();
    await reg.register({ projectId: "a", baseVersion: "v1" });
    await reg.register({ projectId: "b", baseVersion: "v1" });
    await reg.register({ projectId: "a", baseVersion: "v2" }); // update a

    const list = await reg.list();
    expect(list.map((e) => [e.projectId, e.baseVersion])).toEqual([
      ["b", "v1"],
      ["a", "v2"],
    ]);
  });

  it("removes an entry; a missing id is a no-op", async () => {
    const { reg } = registry();
    await reg.register({ projectId: "a", baseVersion: "v1" });
    await reg.register({ projectId: "b", baseVersion: "v1" });
    await reg.remove("a");
    await reg.remove("nope"); // no-op
    expect((await reg.list()).map((e) => e.projectId)).toEqual(["b"]);
  });

  it("persists through the store blob (a fresh registry over the same store sees the catalog)", async () => {
    const store = new MemoryWorkspaceStore();
    await new WorkspaceRegistry(store).register({ projectId: "p", baseVersion: "v1" });
    // a new registry instance backed by the same store reads the persisted blob.
    expect(await new WorkspaceRegistry(store).list()).toEqual([{ projectId: "p", branch: DEFAULT_BRANCH, baseVersion: "v1" }]);
  });

  it("reads a corrupt blob as empty rather than throwing", async () => {
    const store = new MemoryWorkspaceStore();
    await store.saveRegistry(new TextEncoder().encode("not json{"));
    expect(await new WorkspaceRegistry(store).list()).toEqual([]);
  });
});
