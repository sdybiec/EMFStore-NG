import { describe, expect, it } from "vitest";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import {
  checkpointBytes,
  entrySlot,
  readCheckpoint,
  replay,
  shouldFold,
  SnapshotJournalError,
  writeEntry,
  FOLD_AFTER_ENTRIES,
} from "../src/workspace/snapshot-journal.js";
// The Node runners' copy of the layout (they build no TypeScript); pinned here so the two cannot drift apart.
import * as mirror from "../../vellum-engine-mergecore/parity/journal-mirror.mjs";

const text = (bytes: Uint8Array) => new TextDecoder().decode(bytes);

describe("the base snapshot journal's layout", () => {
  it("labels a checkpoint without re-encoding the project, and reads either form", () => {
    const project = JSON.stringify({ elements: [{ id: "a", note: 'has "quotes" and ,"project": inside' }] });
    const bytes = checkpointBytes('v"7', project);
    expect(readCheckpoint(bytes)).toEqual({ version: 'v"7', projectJson: project });
    expect(text(bytes).endsWith(`${project}}`)).toBe(true); // embedded as written
    expect(readCheckpoint(new TextEncoder().encode(project))).toEqual({ version: null, projectJson: project });
  });

  it("is the same layout the Node runners' mirror writes and reads", () => {
    const project = JSON.stringify({ elements: [] });
    expect(text(mirror.checkpointBytes("v3", project))).toBe(text(checkpointBytes("v3", project)));
    expect(mirror.readCheckpoint(checkpointBytes("v3", project))).toEqual(readCheckpoint(checkpointBytes("v3", project)));
  });
});

describe("replaying the journal to the version the log names", () => {
  async function storeWith(checkpoint: Uint8Array, entries: Array<{ from: string; to: string; ops: unknown[] }>) {
    const store = new MemoryWorkspaceStore();
    await store.writeSnapshot("p", checkpoint);
    for (const [i, entry] of entries.entries()) await writeEntry(store, "p", i + 1, entry);
    return store;
  }
  const chain = [
    { from: "v1", to: "v2", ops: [{ n: 2 }] },
    { from: "v2", to: "v3", ops: [{ n: 3 }] },
    { from: "v3", to: "v4", ops: [{ n: 4 }] },
  ];

  it("takes the entries from the checkpoint's version up to the target, and no further", async () => {
    const store = await storeWith(checkpointBytes("v1", "{}"), chain);
    const at3 = await replay(store, "p", (await store.readSnapshot("p"))!, "v3");
    expect(at3.chain.map((e) => e.to)).toEqual(["v2", "v3"]); // the v3→v4 entry never committed
    expect(at3.stored).toBe(3);
    const at4 = await replay(store, "p", (await store.readSnapshot("p"))!, "v4");
    expect(at4.chain.map((e) => e.to)).toEqual(["v2", "v3", "v4"]);
  });

  it("reads entries that start elsewhere as stale: a fold cut short leaves a checkpoint already at the target", async () => {
    const store = await storeWith(checkpointBytes("v4", "{}"), chain);
    const replayed = await replay(store, "p", (await store.readSnapshot("p"))!, "v4");
    expect(replayed.chain).toEqual([]);
    expect(replayed.stored).toBe(3);
  });

  it("starts a bare checkpoint, from before the journal, where its first entry starts", async () => {
    const store = await storeWith(new TextEncoder().encode("{}"), chain);
    const replayed = await replay(store, "p", (await store.readSnapshot("p"))!, "v3");
    expect(replayed.checkpoint.version).toBe("v1");
    expect(replayed.chain).toHaveLength(2);
  });

  it("refuses a chain that cannot reach the logged version, rather than open on the wrong base", async () => {
    const store = await storeWith(checkpointBytes("v1", "{}"), chain);
    await store.deleteProject(entrySlot("p", 2)); // the v2→v3 entry is gone: v1→v2 is all that can be read
    await expect(replay(store, "p", (await store.readSnapshot("p"))!, "v4")).rejects.toThrow(SnapshotJournalError);
  });

  it("folds on the desktop's thresholds: past the entry limit, or past a quarter of the checkpoint", () => {
    expect(shouldFold(FOLD_AFTER_ENTRIES, 1, 1_000_000)).toBe(false);
    expect(shouldFold(FOLD_AFTER_ENTRIES + 1, 1, 1_000_000)).toBe(true);
    expect(shouldFold(3, 250, 1000)).toBe(false);
    expect(shouldFold(3, 251, 1000)).toBe(true);
  });
});
