import { afterEach, describe, expect, it, vi } from "vitest";
import { OpfsPendingLogStore } from "../src/pending/opfs.js";
import { encodeHeader, type PendingLogHeader } from "../src/pending/store.js";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { WorkspaceHost, type SyncEndpoint, type ChangePackageBody, type WireLog } from "../src/runtime/workspace-host.js";
import type { CommitReceipt } from "../src/endpoint.js";
import { FakeBundle } from "./fake-engine.js";

/**
 * Power loss at every write the browser's durable state makes, and a reboot onto whatever survived.
 *
 * <h2>What is being protected</h2>
 * A browser workspace is three things on disk: the base snapshot (IndexedDB), the pending log and the log's header
 * (OPFS). The header's base version says which base the log's operations are expressed against, so the three are only
 * meaningful together. Every reshape of the log — a merge rebasing it onto a new head, a revert emptying it, a commit
 * trimming it — has to move all three from one consistent state to the next, and an offline user's pending edits exist
 * nowhere else: no server has them.
 *
 * <h2>How the disk is modelled</h2>
 * {@link Disk} holds two copies of every file: what has been <em>issued</em> and what has been <em>fsynced</em>. A
 * crash is thrown at the k-th mutating call — a write, truncate or flush on any OPFS file, or a snapshot write or delete
 * on the workspace store — and the reboot sees one of two survivals:
 * <ul>
 *   <li>{@code issued}: everything issued before the crash reached the disk, fsynced or not — and the write the power
 *       failed during reached it <em>torn</em>, its first half only;</li>
 *   <li>{@code zeroed}: the same, except that the torn write reached it at full length with its second half zeros —
 *       what a filesystem that commits the length before the data leaves;</li>
 *   <li>{@code fsynced}: only what was fsynced reached it.</li>
 * </ul>
 * A real disk lands anywhere between the two, so a layout that is safe at both ends of every crash point is the
 * claim. A snapshot write is an IndexedDB transaction, so it lands whole or not at all.
 *
 * <h2>The property</h2>
 * After the reboot the workspace reopens, and what it holds is exactly the state before the operation or exactly the
 * state after it: the same base version, the same base project, the same pending operations. Never a mixture of the
 * two, never a pending log that is empty because the crash came between clearing it and refilling it.
 */

class PowerLoss extends Error {
  constructor() {
    super("power lost");
  }
}

type Survival = "issued" | "zeroed" | "fsynced";
const SURVIVALS: Survival[] = ["issued", "zeroed", "fsynced"];

/** Every file the workspace writes, as issued and as fsynced, and the countdown to the crash. */
class Disk {
  readonly issued = new Map<string, Uint8Array>();
  readonly fsynced = new Map<string, Uint8Array>();
  /** The torn write's file as a filesystem that extended it but never wrote its second half leaves it: zeros. */
  readonly zeroed = new Map<string, Uint8Array>();
  readonly snapshots = new MemoryWorkspaceStore();
  private remaining = Infinity;
  /** Mutating calls made since the last {@link armAt} — the operation's length when nothing crashed. */
  calls = 0;

  armAt(k: number): void {
    this.remaining = k;
    this.calls = 0;
  }

  disarm(): void {
    this.remaining = Infinity;
  }

  /** Counts one mutating call, and throws instead of making it when the countdown has run out. */
  tick(): void {
    this.calls++;
    if (--this.remaining < 0) throw new PowerLoss();
  }

  /** The disk a reboot sees. */
  survivor(survival: Survival): Disk {
    const next = new Disk();
    const from = survival === "fsynced" ? this.fsynced
      : survival === "zeroed" ? new Map([...this.issued, ...this.zeroed]) : this.issued;
    for (const [name, bytes] of from) {
      next.issued.set(name, bytes.slice());
      next.fsynced.set(name, bytes.slice());
    }
    next.copySnapshotsFrom(this.snapshots);
    return next;
  }

  private copySnapshotsFrom(store: MemoryWorkspaceStore): void {
    (this.snapshots as unknown as { snapshots: Map<string, Uint8Array> }).snapshots = new Map(
      [...(store as unknown as { snapshots: Map<string, Uint8Array> }).snapshots].map(([k, v]) => [k, v.slice()]),
    );
  }

  /** The workspace store, with every write counted as a crash point. A write lands whole: it is a transaction. */
  workspaceStore(): MemoryWorkspaceStore {
    const disk = this;
    const store = this.snapshots;
    return new Proxy(store, {
      get(target, prop, receiver) {
        const value = Reflect.get(target, prop, receiver);
        if (prop === "writeSnapshot" || prop === "deleteProject") {
          return async (...args: unknown[]) => {
            disk.tick();
            return (value as (...a: unknown[]) => Promise<void>).apply(target, args);
          };
        }
        return typeof value === "function" ? value.bind(target) : value;
      },
    });
  }

  /** Installs an OPFS whose files are this disk's. */
  installOpfs(): void {
    const disk = this;
    const makeDir = (prefix: string): unknown => ({
      async getDirectoryHandle(name: string) {
        return makeDir(`${prefix}${name}/`);
      },
      async getFileHandle(name: string) {
        const path = `${prefix}${name}`;
        return { createSyncAccessHandle: async () => new DiskFile(disk, path) };
      },
    });
    vi.stubGlobal("navigator", { storage: { getDirectory: async () => makeDir("") } });
  }
}

/** One OPFS sync access handle over a {@link Disk} file. */
class DiskFile {
  constructor(
    private readonly disk: Disk,
    private readonly path: string,
  ) {
    if (!disk.issued.has(path)) {
      disk.issued.set(path, new Uint8Array(0));
      disk.fsynced.set(path, new Uint8Array(0));
    }
  }

  private get bytes(): Uint8Array {
    return this.disk.issued.get(this.path)!;
  }

  read(into: Uint8Array, options?: { at?: number }): number {
    const at = options?.at ?? 0;
    const n = Math.max(0, Math.min(into.length, this.bytes.length - at));
    into.set(this.bytes.subarray(at, at + n));
    return n;
  }

  write(data: Uint8Array, options?: { at?: number }): number {
    const at = options?.at ?? 0;
    try {
      this.disk.tick();
    } catch (powerLoss) {
      // The write the power failed during is TORN: the first half of it reached the disk. Without this the model
      // would land every write whole, and a slot's length bounds and checksum could both be deleted with every test
      // here still green. A prefix exercises the bounds; the zero-filled copy below exercises the checksum.
      this.place(data.subarray(0, Math.floor(data.length / 2)), at);
      // ...or, on a filesystem that updates the length before the data, all of it — with the second half zeros. The
      // file is then the right size and only its contents are wrong, which a length check cannot see.
      const zeroFilled = new Uint8Array(data.length);
      zeroFilled.set(data.subarray(0, Math.floor(data.length / 2)));
      const grown = new Uint8Array(Math.max(this.bytes.length, at + data.length));
      grown.set(this.bytes);
      grown.set(zeroFilled, at);
      this.disk.zeroed.set(this.path, grown);
      throw powerLoss;
    }
    this.place(data, at);
    return data.length;
  }

  private place(data: Uint8Array, at: number): void {
    const grown = new Uint8Array(Math.max(this.bytes.length, at + data.length));
    grown.set(this.bytes);
    grown.set(data, at);
    this.disk.issued.set(this.path, grown);
  }

  truncate(size: number): void {
    this.disk.tick();
    this.disk.issued.set(this.path, this.bytes.slice(0, size));
  }

  getSize(): number {
    return this.bytes.length;
  }

  flush(): void {
    this.disk.tick();
    this.disk.fsynced.set(this.path, this.bytes.slice());
  }

  close(): void {}
}

/** A server with one incoming change waiting, so `update` merges and rebases. */
class OneIncomingChange implements SyncEndpoint {
  head = "v1";
  async stateDigest(): Promise<string | null> {
    return null;
  }
  async headOf(): Promise<string> {
    return this.head;
  }
  async getChanges(): Promise<unknown> {
    return [{ op: "incoming", n: 1 }];
  }
  async checkout(): Promise<{ project: unknown; version: string }> {
    throw new Error("not used");
  }
  async checkoutVersion(): Promise<{ project: unknown; version: string }> {
    throw new Error("not used");
  }
  async share(): Promise<{ version: string }> {
    throw new Error("not used");
  }
  async commit(_p: string, branch: string, _base: string, _body: ChangePackageBody, _log: WireLog): Promise<CommitReceipt> {
    return { version: "v2", branch, sequence: 2 };
  }
}

/** Each fetch finds the server one version further on: two updates in a row both merge, and both journal. */
class MovingHead extends OneIncomingChange {
  private heads = ["v1", "v3"];
  override async headOf(): Promise<string> {
    return this.heads.length > 1 ? this.heads.shift()! : this.heads[0]!;
  }
}

interface Observed {
  baseVersion: string;
  baseProject: string;
  pending: string;
}

async function hostOn(disk: Disk, endpoint: SyncEndpoint = new OneIncomingChange()): Promise<WorkspaceHost> {
  disk.installOpfs();
  const pendingLog = await OpfsPendingLogStore.open("proj");
  let tokens = 0;
  return new WorkspaceHost({
    bundle: new FakeBundle(),
    store: disk.workspaceStore(),
    pendingLog,
    endpoint,
    projectId: "proj",
    newCommitToken: () => `token-${++tokens}`,
  });
}

function observe(host: WorkspaceHost): Observed {
  const project = host.project() as { base: unknown };
  return { baseVersion: host.baseVersion(), baseProject: JSON.stringify(project.base), pending: JSON.stringify(host.pending()) };
}

/** A workspace at v0 with three offline edits, which nothing but this disk holds. */
async function workspaceWithOfflineEdits(disk: Disk, endpoint?: SyncEndpoint): Promise<WorkspaceHost> {
  const host = await hostOn(disk, endpoint);
  await host.open({ elements: ["base"] }, "v0");
  await host.record([{ op: "edit", n: 1 }]);
  await host.record([{ op: "edit", n: 2 }]);
  await host.record([{ op: "edit", n: 3 }]);
  return host;
}

/**
 * Runs `operation` once to count its writes, then once per crash point and survival, rebooting onto what survived
 * and asserting the reopened workspace is the state before or the state after — and that some crash points land on
 * each, so the sweep is not vacuous.
 */
async function everyCrashPoint(
  operation: (host: WorkspaceHost) => Promise<unknown>,
  endpoint: () => SyncEndpoint | undefined = () => undefined,
  prepare: (host: WorkspaceHost) => Promise<unknown> = async () => {},
): Promise<void> {
  const clean = new Disk();
  const cleanHost = await workspaceWithOfflineEdits(clean, endpoint());
  await prepare(cleanHost);
  const before = observe(cleanHost);
  clean.armAt(Infinity);
  await operation(cleanHost);
  const length = clean.calls;
  const after = observe(cleanHost);
  expect(after).not.toEqual(before); // the operation has to change something, or there is nothing to protect
  expect(length).toBeGreaterThan(0);

  const landed = { before: 0, after: 0 };
  for (const survival of SURVIVALS) {
    for (let k = 0; k <= length; k++) {
      const disk = new Disk();
      const host = await workspaceWithOfflineEdits(disk, endpoint());
      await prepare(host);
      disk.armAt(k);
      try {
        await operation(host);
      } catch (error) {
        if (!(error instanceof PowerLoss)) throw error;
      }
      disk.disarm();
      const rebooted = disk.survivor(survival);
      const reopened = await hostOn(rebooted);
      await reopened.open();
      const seen = observe(reopened);
      const which = JSON.stringify(seen) === JSON.stringify(before) ? "before"
        : JSON.stringify(seen) === JSON.stringify(after) ? "after" : null;
      expect(which, `crash at write ${k} of ${length}, ${survival} survived: reopened as ${JSON.stringify(seen)}`)
        .not.toBeNull();
      landed[which!]++;
    }
  }
  expect(landed.before).toBeGreaterThan(0);
  expect(landed.after).toBeGreaterThan(0);
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("a power loss during a reshape of the browser's pending log", () => {
  it("leaves a merge either not started or finished — the rebase", async () => {
    await everyCrashPoint((host) => host.update("PreferLocal"));
  });

  it("leaves a revert either not started or finished — the rewrite", async () => {
    await everyCrashPoint((host) => host.revert());
  });

  it("leaves an edit either recorded or not — a torn append", async () => {
    // The append is the one write here that is not a whole-slot replacement, so the slot checksum does not cover
    // it. Under `zeroed` its body comes back as zeros at full length; only the record's own checksum can refuse it.
    await everyCrashPoint((host) => host.record([{ op: "edit", n: 4 }]));
  });

  it("leaves a commit either not started or finished", async () => {
    await everyCrashPoint((host) => host.commitWithRebase("m"));
  });
});

describe("a power loss in the base snapshot's journal", () => {
  it("leaves a second journalled sync either not started or finished", async () => {
    // The first update leaves an entry; this one appends the second, so a crash lands between a written entry and
    // the log's replace with another entry already beside the checkpoint.
    await everyCrashPoint(
      (host) => host.update("PreferLocal"),
      () => new MovingHead(),
      (host) => host.update("PreferLocal"), // the first entry, already beside the checkpoint
    );
  });

  it("leaves a fold on reopen either undone or done, at every write it makes", async () => {
    // A workspace whose journal is long beside its checkpoint, so the next open folds it: one checkpoint write, then
    // the entries deleted. Every crash point inside that open must reopen onto the same state.
    const prepared = async () => {
      const disk = new Disk();
      const host = await workspaceWithOfflineEdits(disk);
      await host.update("PreferLocal");
      return { disk, expected: observe(host) };
    };
    const clean = await prepared();
    clean.disk.armAt(Infinity);
    await (await hostOn(clean.disk)).open();
    const writes = clean.disk.calls;
    expect(writes).toBeGreaterThanOrEqual(2); // the checkpoint and at least one entry's deletion: a real fold
    for (const survival of SURVIVALS) {
      for (let k = 0; k <= writes; k++) {
        const { disk, expected } = await prepared();
        disk.armAt(k);
        try {
          await (await hostOn(disk)).open();
        } catch (error) {
          if (!(error instanceof PowerLoss)) throw error;
        }
        disk.disarm();
        const reopened = await hostOn(disk.survivor(survival));
        await reopened.open();
        expect(observe(reopened), `crash at write ${k} of ${writes} in the fold, ${survival} survived`).toEqual(expected);
      }
    }
  });
});

describe("OpfsPendingLogStore.replace", () => {
  const header = (base: string, token: string | null = null): PendingLogHeader =>
    ({ projectId: "p", baseVersion: base, commitToken: token });
  const bytes = (s: string) => new TextEncoder().encode(s);
  const text = (records: Uint8Array[]) => records.map((r) => new TextDecoder().decode(r));

  it("installs the records and the header together, or neither, at every crash point", async () => {
    const outcomes = new Set<string>();
    for (const survival of SURVIVALS) {
      for (let k = 0; ; k++) {
        const disk = new Disk();
        disk.installOpfs();
        const store = await OpfsPendingLogStore.open("p");
        store.replace([bytes("a"), bytes("b")], header("v0"));
        store.append(bytes("c"));
        disk.armAt(k);
        let finished = true;
        try {
          store.replace([bytes("x")], header("v1", "t"));
        } catch (error) {
          if (!(error instanceof PowerLoss)) throw error;
          finished = false;
        }
        disk.disarm();
        const rebooted = disk.survivor(survival);
        rebooted.installOpfs();
        const reopened = await OpfsPendingLogStore.open("p");
        const seen = JSON.stringify([text(reopened.readAll()), reopened.readHeader()]);
        const old = JSON.stringify([["a", "b", "c"], header("v0")]);
        const next = JSON.stringify([["x"], header("v1", "t")]);
        expect([old, next], `crash at ${k}, ${survival}`).toContain(seen);
        if (finished) expect(seen).toBe(next); // a replace that returned is durable
        outcomes.add(seen === old ? "old" : "new");
        if (finished) break;
      }
    }
    expect(outcomes).toEqual(new Set(["old", "new"]));
  });

  it("appends over a torn last record, not behind it, so the next append is read back", async () => {
    const disk = new Disk();
    disk.installOpfs();
    const store = await OpfsPendingLogStore.open("p");
    store.replace([bytes("a")], header("v0"));
    disk.armAt(0);
    // The disk model tears the write the power fails during: the length prefix and the start of the body land.
    expect(() => store.append(bytes("a torn record"))).toThrow(PowerLoss);
    disk.disarm();

    const rebooted = disk.survivor("issued");
    rebooted.installOpfs();
    const reopened = await OpfsPendingLogStore.open("p");
    reopened.append(bytes("next"));
    rebooted.installOpfs();
    const again = await OpfsPendingLogStore.open("p");
    expect(text(again.readAll())).toEqual(["a", "next"]);
  });

  it("migrates a log written before slots existed, and loses nothing if the migration is cut short", async () => {
    const legacy = () => {
      const disk = new Disk();
      // The framing before records carried checksums — [len][body] — which is what a pre-1.0.0 log holds.
      const legacyRecord = (body: Uint8Array) => {
        const out = new Uint8Array(4 + body.length);
        new DataView(out.buffer).setInt32(0, body.length, false);
        out.set(body, 4);
        return out;
      };
      disk.issued.set("p/pending.log", new Uint8Array([...legacyRecord(bytes("a")), ...legacyRecord(bytes("b"))]));
      disk.issued.set("p/header", encodeHeader(header("v7", "tok")));
      for (const [name, b] of disk.issued) disk.fsynced.set(name, b.slice());
      return disk;
    };
    const expected = JSON.stringify([["a", "b"], header("v7", "tok")]);
    for (const survival of SURVIVALS) {
      for (let k = 0; ; k++) {
        const disk = legacy();
        disk.installOpfs();
        disk.armAt(k);
        let finished = true;
        try {
          await OpfsPendingLogStore.open("p");
        } catch (error) {
          if (!(error instanceof PowerLoss)) throw error;
          finished = false;
        }
        disk.disarm();
        const rebooted = disk.survivor(survival);
        rebooted.installOpfs();
        const reopened = await OpfsPendingLogStore.open("p");
        expect(JSON.stringify([text(reopened.readAll()), reopened.readHeader()]), `crash at ${k}, ${survival}`)
          .toBe(expected);
        if (finished) break;
      }
    }
  });
});
