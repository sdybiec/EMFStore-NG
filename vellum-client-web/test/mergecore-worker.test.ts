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
import { WorkspaceBusyError } from "../src/errors.js";
import { isExclusiveAccessError } from "../src/pending/opfs.js";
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

  /** No snapshot here, so no digest — see the note in `fake-engine.ts`; `null` is a real answer, not a shrug. */
  async stateDigest(): Promise<string | null> {
    return null;
  }
  head = "v0";
  incoming: unknown = [];
  committed: { base: string; body: ChangePackageBody; log: WireLog } | null = null;
  async headOf(): Promise<string> {
    return this.head;
  }
  async getChanges(): Promise<unknown> {
    return this.incoming;
  }

  /**
   * The three read verbs this "scriptable in-memory server" was missing.
   *
   * `implements SyncEndpoint` has always been on this class; nothing checked it, so a fake that could not check out
   * or share stood in for a server that must. They throw rather than returning something plausible: this file's
   * tests drive the sync loop and never read, and a fake that answered a verb nobody meant to call would be a
   * silent stub, which is the failure mode this whole exercise is about.
   */
  async checkout(): Promise<{ project: unknown; version: string }> {
    throw new Error("this fake serves the worker's sync loop; no test here checks out");
  }

  async checkoutVersion(): Promise<{ project: unknown; version: string }> {
    throw new Error("this fake serves the worker's sync loop; no test here checks out a version");
  }

  async share(): Promise<{ version: string }> {
    throw new Error("this fake serves the worker's sync loop; no test here shares");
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

  it("re-raises a single-writer WorkspaceBusyError across the worker boundary (its name survives)", async () => {
    const { scope, worker } = fakeWorkerPair();
    // The OPFS store rejects when another live worker holds the workspace's sync handle; the worker posts the error
    // kind and the main thread must rebuild the *typed* WorkspaceBusyError, not a generic startup failure.
    const { env } = fakeEnv({
      openPendingLog: async () => {
        throw new WorkspaceBusyError('workspace "proj" is already open in another tab or worker');
      },
    });
    runMergeCoreWorker(scope, env);
    const rejection = connectMergeCoreWorker(worker, config);
    await expect(rejection).rejects.toBeInstanceOf(WorkspaceBusyError);
    await expect(rejection).rejects.toThrow(/already open in another tab/);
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

describe("OPFS exclusive-access classification (multi-tab single-writer)", () => {
  it("recognizes the browser's sync-handle contention by DOMException name", () => {
    expect(isExclusiveAccessError({ name: "NoModificationAllowedError", message: "…" })).toBe(true);
    expect(isExclusiveAccessError({ name: "InvalidStateError", message: "…" })).toBe(true);
  });
  it("recognizes it by message when the name is generic", () => {
    expect(
      isExclusiveAccessError(new Error("Access Handles cannot be created if there is another open Access Handle …")),
    ).toBe(true);
    expect(isExclusiveAccessError(new Error("another open Writable stream associated with the same file"))).toBe(true);
  });
  it("does not misclassify unrelated errors or non-errors", () => {
    expect(isExclusiveAccessError(new Error("quota exceeded"))).toBe(false);
    expect(isExclusiveAccessError({ name: "NotFoundError" })).toBe(false);
    expect(isExclusiveAccessError(null)).toBe(false);
    expect(isExclusiveAccessError("nope")).toBe(false);
  });
});
