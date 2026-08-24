import { describe, expect, it } from "vitest";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { MemoryPendingLogStore } from "../src/pending/store.js";
import {
  runMergeCoreWorker,
  connectMergeCoreWorker,
  defaultWorkerEnv,
  type MergeCoreWorkerEnv,
  type WorkerScope,
} from "../src/runtime/mergecore-worker.js";
import type { WorkerLike } from "../src/runtime/protocol.js";
import type { SyncEndpoint, ChangePackageBody, WireLog } from "../src/runtime/workspace-host.js";
import { FakeBundle } from "./fake-engine.js";

/**
 * A fake `Worker` channel: two connected ends (a worker-global scope and a main-thread worker handle) that deliver
 * `postMessage` to each other's `message` listeners on a microtask — a stand-in for the real main↔worker `postMessage`
 * pair, so the init handshake + RPC can be driven in one process.
 */
function fakeWorkerPair(): { scope: WorkerScope; worker: WorkerLike } {
  const scopeListeners: Array<(e: { data: unknown }) => void> = [];
  const workerListeners: Array<(e: { data: unknown }) => void> = [];
  const scope: WorkerScope = {
    postMessage: (m) => queueMicrotask(() => workerListeners.forEach((l) => l({ data: m }))),
    addEventListener: (_t, l) => scopeListeners.push(l),
    importScripts: () => {},
    name: "test",
  };
  const worker: WorkerLike = {
    postMessage: (m) => queueMicrotask(() => scopeListeners.forEach((l) => l({ data: m }))),
    addEventListener: (_t, l) => workerListeners.push(l),
  };
  return { scope, worker };
}

/** A scriptable in-memory server transport for the worker's sync loop. */
class FakeEndpoint implements SyncEndpoint {
  head = "v0";
  incoming: unknown = [];
  committed: { base: string; body: ChangePackageBody; log: WireLog } | null = null;
  async headOf(): Promise<string> {
    return this.head;
  }
  async getChanges(): Promise<unknown> {
    return this.incoming;
  }
  async commit(_p: string, branch: string, expectedBase: string, changePackage: ChangePackageBody, log: WireLog) {
    this.committed = { base: expectedBase, body: changePackage, log };
    return { version: "v2", branch, sequence: 1 };
  }
}

function fakeEnv(overrides: Partial<MergeCoreWorkerEnv> = {}): {
  env: MergeCoreWorkerEnv;
  store: MemoryWorkspaceStore;
  log: MemoryPendingLogStore;
  endpoint: FakeEndpoint;
} {
  const store = new MemoryWorkspaceStore();
  const log = new MemoryPendingLogStore();
  const endpoint = new FakeEndpoint();
  const env: MergeCoreWorkerEnv = {
    importBundle: () => {},
    resolveBundle: () => new FakeBundle(),
    openWorkspaceStore: async () => store,
    openPendingLog: async () => log,
    makeEndpoint: () => endpoint,
    ...overrides,
  };
  return { env, store, log, endpoint };
}

const config = { bundleScripts: ["boot.js", "jre.js", "app.js"], projectId: "proj", baseUrl: "http://server" };

describe("merge-core worker entry", () => {
  it("completes the init handshake and drives the offline loop through the RPC", async () => {
    const { scope, worker } = fakeWorkerPair();
    const { env, store, endpoint } = fakeEnv();
    runMergeCoreWorker(scope, env);

    const client = await connectMergeCoreWorker(worker, config);

    // open → record → update → commit, all over the worker RPC, backed by the real WorkspaceHost + real stores.
    await client.call("open", { elements: [] }, "v0");
    expect(await client.call("baseVersion")).toBe("v0");

    await client.call("record", [{ op: "a" }]);
    expect(await client.call("hasPending")).toBe(true);

    endpoint.head = "v1";
    endpoint.incoming = [{ op: "r" }];
    const update = (await client.call("update", "PreferLocal")) as { status: string; version: string };
    expect(update).toMatchObject({ status: "MERGED", version: "v1" });

    const commit = (await client.call("commit", "sync")) as { status: string; version: string };
    expect(commit).toEqual({ status: "COMMITTED", version: "v2" });
    // The commit went to the fake server as the WireCodec envelope with the top-level log mirroring it.
    expect(endpoint.committed?.body.logMessage).toEqual({ author: "browser", timestamp: null, message: "sync" });
    expect(endpoint.committed?.log).toEqual(endpoint.committed?.body.logMessage);

    // The real stores were driven: a base-state snapshot was persisted for the project slot.
    expect(await store.readSnapshot(store.projectSlot("proj"))).not.toBeNull();
  });

  it("uses the configured project id to scope the pending log and store defaults", async () => {
    const { scope, worker } = fakeWorkerPair();
    let openedLogName: string | null = null;
    let openedDbName: string | null = null;
    const base = fakeEnv();
    const env: MergeCoreWorkerEnv = {
      ...base.env,
      openPendingLog: async (name) => {
        openedLogName = name;
        return base.log;
      },
      openWorkspaceStore: async (dbName) => {
        openedDbName = dbName;
        return base.store;
      },
    };
    runMergeCoreWorker(scope, env);
    await connectMergeCoreWorker(worker, config);
    expect(openedLogName).toBe("vellum-pending-proj");
    expect(openedDbName).toBe("vellum-workspace");
  });

  it("rejects the connection when the worker fails to start", async () => {
    const { scope, worker } = fakeWorkerPair();
    const { env } = fakeEnv({
      resolveBundle: () => {
        throw new Error("bundle not loaded");
      },
    });
    runMergeCoreWorker(scope, env);
    await expect(connectMergeCoreWorker(worker, config)).rejects.toThrow(/failed to start: bundle not loaded/);
  });

  it("defaultWorkerEnv exposes the real store + transport factories", () => {
    const scope = { importScripts: () => {}, name: "w", postMessage: () => {}, addEventListener: () => {} } as WorkerScope;
    const env = defaultWorkerEnv(scope);
    expect(typeof env.openWorkspaceStore).toBe("function");
    expect(typeof env.openPendingLog).toBe("function");
    expect(typeof env.makeEndpoint).toBe("function");
    // makeEndpoint constructs a RepositoryEndpoint over a VellumTransport without touching the network.
    expect(env.makeEndpoint("http://server", "sid")).toBeDefined();
  });
});
