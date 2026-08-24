import { describe, expect, it } from "vitest";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { MemoryPendingLogStore } from "../src/pending/store.js";
import { loopback } from "../src/runtime/protocol.js";
import { WorkspaceClient } from "../src/runtime/client.js";
import { serveEngine } from "../src/runtime/host.js";
import { type LockManagerLike } from "../src/runtime/locks.js";
import {
  WorkspaceHost,
  createWorkspaceHostEngine,
  WORKSPACE_HOST_MUTATING_METHODS,
  type SyncEndpoint,
  type ChangePackageBody,
  type WireLog,
} from "../src/runtime/workspace-host.js";
import type { MergeCoreBundle, WorkspaceSession } from "../src/runtime/engine.js";

const decoder = new TextDecoder();

/**
 * A faithful stand-in for the transpiled engine at the *orchestration* level: it models base state vs pending vs
 * version (so `baseProject` / reopen round-trips work) without the real merge algebra — which the real transpiled
 * engine drives through the same host in `run-parity-store.mjs`. The point here is to pin the host's store/transport
 * orchestration exactly.
 */
class FakeBundle implements MergeCoreBundle {
  mergeJson(): string {
    return "{}";
  }
  maxSeverity(a: string, b: string): string {
    return a >= b ? a : b;
  }
  openSession(baseJson: string, _projectId: string, baseVersion: string): WorkspaceSession {
    return new FakeSession(JSON.parse(baseJson), baseVersion);
  }
}

class FakeSession implements WorkspaceSession {
  private pendingOps: unknown[] = [];
  constructor(
    private baseState: unknown,
    private version: string,
  ) {}
  recordAll(opsJson: string): void {
    this.pendingOps.push(...(JSON.parse(opsJson) as unknown[]));
  }
  applyIncoming(incomingJson: string, policy: string, headVersion: string): string {
    const incoming = JSON.parse(incomingJson) as unknown[];
    if (policy !== "AbortOnHardConflict") {
      this.baseState = { head: headVersion, from: this.baseState }; // stand-in for base+incoming
      this.pendingOps = incoming; // rebased local
      this.version = headVersion;
      return JSON.stringify({ status: "MERGED", decisionCount: incoming.length, mergedProject: this.project0(), mergedPending: this.pendingOps });
    }
    return JSON.stringify({ status: "ABORTED", decisionCount: incoming.length, mergedProject: this.project0(), mergedPending: this.pendingOps });
  }
  private project0(): unknown {
    return { base: this.baseState, pending: this.pendingOps };
  }
  project(): string {
    return JSON.stringify(this.project0());
  }
  pending(): string {
    return JSON.stringify(this.pendingOps);
  }
  baseProject(): string {
    return JSON.stringify(this.baseState);
  }
  changePackageJson(author: string, message: string): string {
    // Stand-in for the WireCodec envelope: canonization is identity here, timestamp null (see the real engine).
    return JSON.stringify({ operations: this.pendingOps, logMessage: { author, timestamp: null, message } });
  }
  baseVersion(): string {
    return this.version;
  }
  hasPending(): boolean {
    return this.pendingOps.length > 0;
  }
  markCommitted(newVersion: string): void {
    this.pendingOps = [];
    this.version = newVersion;
  }
  revert(): void {
    this.pendingOps = [];
  }
}

/** A scriptable in-memory server transport, recording the commit body it received. */
class FakeEndpoint implements SyncEndpoint {
  head = "v0";
  incoming: unknown = [];
  committed: { base: string; body: ChangePackageBody; log: WireLog } | null = null;
  private seq = 0;

  async headOf(): Promise<string> {
    return this.head;
  }
  async getChanges(): Promise<unknown> {
    return this.incoming;
  }
  async commit(_projectId: string, branch: string, expectedBase: string, changePackage: ChangePackageBody, log: WireLog): Promise<{ version: string; branch: string; sequence: number }> {
    this.committed = { base: expectedBase, body: changePackage, log };
    return { version: `v${++this.seq + 1}`, branch, sequence: this.seq };
  }
}

class SerializingLocks implements LockManagerLike {
  readonly log: string[] = [];
  private readonly tail = new Map<string, Promise<unknown>>();
  request<T>(name: string, _o: { mode?: "exclusive" | "shared" }, cb: () => Promise<T>): Promise<T> {
    const prior = this.tail.get(name) ?? Promise.resolve();
    const run = prior.then(async () => {
      this.log.push(`acquire:${name}`);
      try {
        return await cb();
      } finally {
        this.log.push(`release:${name}`);
      }
    });
    this.tail.set(name, run.then(() => undefined, () => undefined));
    return run;
  }
}

function makeHost(store = new MemoryWorkspaceStore(), log = new MemoryPendingLogStore(), endpoint = new FakeEndpoint()) {
  const host = new WorkspaceHost({ bundle: new FakeBundle(), store, pendingLog: log, endpoint, projectId: "proj" });
  return { host, store, log, endpoint };
}

describe("WorkspaceHost — async stores around the session", () => {
  it("open (fresh) initializes and persists the base snapshot + header", async () => {
    const { host, store, log } = makeHost();
    await host.open({ elements: [] }, "v0");
    expect(decoder.decode((await store.readSnapshot(store.projectSlot("proj")))!)).toBe(JSON.stringify({ elements: [] }));
    expect(log.readHeader()).toEqual({ projectId: "proj", baseVersion: "v0", commitToken: null });
    expect(host.baseVersion()).toBe("v0");
  });

  it("record appends each edit durably to the pending log", async () => {
    const { host, log } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "a" }, { op: "b" }]);
    const records = log.readAll().map((r) => JSON.parse(decoder.decode(r)));
    expect(records).toEqual([{ op: "a" }, { op: "b" }]);
    expect(host.hasPending()).toBe(true);
  });

  it("recovers the working state on reopen from the persisted snapshot + pending log (crash recovery)", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const first = makeHost(store, log);
    await first.host.open({ elements: ["seed"] }, "v0");
    await first.host.record([{ op: "edit1" }]);

    // A fresh host over the SAME durable stores (a new tab / a reload) recovers without the server.
    const second = makeHost(store, log);
    await second.host.open(); // no initialBase — recover from snapshot
    expect(second.host.baseVersion()).toBe("v0");
    expect(second.host.pending()).toEqual([{ op: "edit1" }]);
    expect(second.host.project()).toEqual({ base: { elements: ["seed"] }, pending: [{ op: "edit1" }] });
  });

  it("update pulls from the endpoint, reconciles, and flushes the new base snapshot + rebased log", async () => {
    const { host, store, log, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "local" }]);
    endpoint.head = "v1";
    endpoint.incoming = [{ op: "remote" }];

    const out = await host.update("PreferLocal");
    expect(out).toMatchObject({ status: "MERGED", version: "v1" });
    expect(host.baseVersion()).toBe("v1");
    // snapshot is the new base state (baseProject), pending log holds the rebased edits.
    expect(decoder.decode((await store.readSnapshot(store.projectSlot("proj")))!)).toBe(JSON.stringify({ head: "v1", from: { elements: [] } }));
    expect(log.readAll().map((r) => JSON.parse(decoder.decode(r)))).toEqual([{ op: "remote" }]);
    expect(log.readHeader()?.baseVersion).toBe("v1");
  });

  it("update short-circuits when already at head (no fetch, no flush)", async () => {
    const { host, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    endpoint.head = "v0";
    expect(await host.update("PreferLocal")).toEqual({ status: "UP_TO_DATE", version: "v0" });
  });

  it("commit sends the change package, confirms locally, and flushes", async () => {
    const { host, store, log, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "local" }]);

    const out = await host.commit("my message");
    expect(out.status).toBe("COMMITTED");
    // The commit body is the WireCodec envelope; the top-level log mirrors the change package's logMessage.
    const wireLog = { author: "browser", timestamp: null, message: "my message" };
    expect(endpoint.committed).toEqual({
      base: "v0",
      body: { operations: [{ op: "local" }], logMessage: wireLog },
      log: wireLog,
    });
    expect(host.hasPending()).toBe(false);
    expect(host.baseVersion()).toBe(out.version);
    expect(log.readAll()).toEqual([]); // cleared after commit
    expect(log.readHeader()?.baseVersion).toBe(out.version);
    void store;
  });

  it("commit is a no-op on a clean workspace", async () => {
    const { host, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    expect(await host.commit("x")).toEqual({ status: "NOTHING_TO_COMMIT", version: "v0" });
    expect(endpoint.committed).toBeNull();
  });
});

describe("WorkspaceHost over the worker runtime", () => {
  it("serves the SDK verbs, mutations under the write lock and reads without", async () => {
    const locks = new SerializingLocks();
    const { host, endpoint } = makeHost();
    const [main, worker] = loopback();
    serveEngine(worker, createWorkspaceHostEngine(host), {
      mutatingMethods: WORKSPACE_HOST_MUTATING_METHODS,
      workspaceId: "proj",
      locks,
    });
    const client = new WorkspaceClient(main);

    await client.call("open", { elements: [] }, "v0");
    await client.call("record", [{ op: "a" }]);
    endpoint.head = "v1";
    endpoint.incoming = [{ op: "r" }];
    await client.call("update", "PreferLocal");
    await client.call("commit", "msg");
    expect(locks.log.filter((e) => e === "acquire:vellum:writer:proj")).toHaveLength(4); // open, record, update, commit

    locks.log.length = 0;
    expect(await client.call("baseVersion")).toBeTypeOf("string");
    await client.call("project");
    await client.call("pending");
    await client.call("hasPending");
    expect(locks.log).toEqual([]); // reads never lock
  });
});
