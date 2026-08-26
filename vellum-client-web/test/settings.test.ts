import { describe, expect, it } from "vitest";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { SettingsStore } from "../src/workspace/settings.js";

describe("SettingsStore", () => {
  const open = () => new SettingsStore(new MemoryWorkspaceStore());

  it("returns null / fallback for a missing key and round-trips a set value", async () => {
    const s = open();
    expect(await s.get("k")).toBeNull();
    expect(await s.getOr("k", "def")).toBe("def");
    await s.set("k", "v");
    expect(await s.get("k")).toBe("v");
    expect(await s.getOr("k", "def")).toBe("v");
    expect(await s.has("k")).toBe(true);
  });

  it("lists keys and entries, and remove/clear drop them", async () => {
    const s = open();
    await s.set("a", "1");
    await s.set("b", "2");
    expect(await s.keys()).toEqual(["a", "b"]);
    expect(await s.entries()).toEqual({ a: "1", b: "2" });

    await s.remove("a");
    expect(await s.has("a")).toBe(false);
    expect(await s.keys()).toEqual(["b"]);

    await s.clear();
    expect(await s.entries()).toEqual({});
  });

  it("remove of a missing key is a no-op", async () => {
    const s = open();
    await s.set("a", "1");
    await s.remove("nope");
    expect(await s.entries()).toEqual({ a: "1" });
  });

  it("persists across a fresh SettingsStore over the same backing store", async () => {
    const store = new MemoryWorkspaceStore();
    await new SettingsStore(store).set("theme", "dark");
    // a new instance (a reload) reads the persisted blob
    expect(await new SettingsStore(store).get("theme")).toBe("dark");
  });

  it("reads a corrupt settings blob as empty rather than throwing", async () => {
    const store = new MemoryWorkspaceStore();
    await store.saveSettings(new TextEncoder().encode("{ not json"));
    const s = new SettingsStore(store);
    expect(await s.entries()).toEqual({});
    await s.set("a", "1"); // and writing recovers
    expect(await s.get("a")).toBe("1");
  });
});
