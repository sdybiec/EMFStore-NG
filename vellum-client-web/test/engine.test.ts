import { describe, expect, it } from "vitest";
import { loopback } from "../src/runtime/protocol.js";
import { WorkspaceClient } from "../src/runtime/client.js";
import { type LockManagerLike } from "../src/runtime/locks.js";
import { startMergeCoreWorker } from "../src/runtime/worker.js";
import {
  createMergeCoreEngine,
  mergeCoreEngineUnderTest,
  resolveMergeCoreBundle,
  MERGE_CORE_NAMESPACE,
  type MergeCoreBundle,
} from "../src/runtime/engine.js";
import { runMergeParity, assertParity } from "../src/parity/runner.js";

/**
 * A faithful stand-in for the transpiled `MergeCoreBundle`: it honours the *contract* (JSON strings across the boundary,
 * `{status, decisionCount, mergedProject, mergedPending}` back) without the real merge algebra — which the
 * `vellum-engine-mergecore` parity harness exercises against the true transpiled bundle. It records the raw arguments it
 * receives so the marshalling can be asserted.
 */
class FakeMergeCoreBundle implements MergeCoreBundle {
  readonly calls: Array<{ base: string; local: string; incoming: string; policy: string }> = [];

  mergeJson(baseJson: string, localJson: string, incomingJson: string, policy: string): string {
    this.calls.push({ base: baseJson, local: localJson, incoming: incomingJson, policy });
    const base = JSON.parse(baseJson) as unknown;
    const incoming = JSON.parse(incomingJson) as { length?: number };
    // A trivial, deterministic "merge": abort keeps base untouched; otherwise base is the merged project.
    const aborted = policy === "AbortOnHardConflict";
    return JSON.stringify({
      status: aborted ? "ABORTED" : "MERGED",
      decisionCount: Array.isArray(incoming) ? incoming.length : 0,
      mergedProject: base,
      mergedPending: [],
    });
  }

  maxSeverity(a: string, b: string): string {
    return a >= b ? a : b;
  }
}

/** A LockManager that serializes callbacks per lock name and logs acquire/release, so lock use is observable. */
class SerializingLocks implements LockManagerLike {
  readonly log: string[] = [];
  private readonly tail = new Map<string, Promise<unknown>>();

  request<T>(name: string, _options: { mode?: "exclusive" | "shared" }, callback: () => Promise<T>): Promise<T> {
    const prior = this.tail.get(name) ?? Promise.resolve();
    const run = prior.then(async () => {
      this.log.push(`acquire:${name}`);
      try {
        return await callback();
      } finally {
        this.log.push(`release:${name}`);
      }
    });
    this.tail.set(
      name,
      run.then(
        () => undefined,
        () => undefined,
      ),
    );
    return run;
  }
}

/** Stands up the real worker bootstrap over an in-memory channel; lock-observing tests drive serveEngine directly. */
function connect(bundle: MergeCoreBundle): WorkspaceClient {
  const [main, worker] = loopback();
  startMergeCoreWorker({ endpoint: worker, bundle, workspaceId: "ws" });
  return new WorkspaceClient(main);
}

describe("resolveMergeCoreBundle", () => {
  it("returns the module registered under the vellum namespace", () => {
    const bundle = new FakeMergeCoreBundle();
    const goog = { module: { get: (name: string) => (name === MERGE_CORE_NAMESPACE ? bundle : undefined) } };
    expect(resolveMergeCoreBundle(goog)).toBe(bundle);
  });

  it("throws a clear error when the bundle is not loaded", () => {
    const goog = { module: { get: () => undefined } };
    expect(() => resolveMergeCoreBundle(goog)).toThrow(/not found — is the merge-core bundle loaded/);
  });

  it("throws when the module is present but the wrong shape", () => {
    const goog = { module: { get: () => ({ mergeJson: 42 }) } };
    expect(() => resolveMergeCoreBundle(goog)).toThrow(/not found/);
  });
});

describe("createMergeCoreEngine over the worker runtime", () => {
  it("round-trips a merge through the RPC boundary, marshalling JSON both ways", async () => {
    const bundle = new FakeMergeCoreBundle();
    const client = connect(bundle);

    const request = {
      base: { elements: [{ id: "book", type: "Book" }] },
      local: [{ op: "attribute", element: "book" }],
      incoming: [{ op: "attribute", element: "book" }, { op: "attribute", element: "book" }],
      policy: "PreferLocal",
    };
    const output = await client.call("merge", request);

    expect(output).toEqual({
      status: "MERGED",
      decisionCount: 2,
      mergedProject: request.base,
      mergedPending: [],
    });
    // The engine received WireCodec JSON *strings*, not structured objects — the boundary is plain text.
    expect(bundle.calls).toHaveLength(1);
    expect(bundle.calls[0]).toEqual({
      base: JSON.stringify(request.base),
      local: JSON.stringify(request.local),
      incoming: JSON.stringify(request.incoming),
      policy: "PreferLocal",
    });
  });

  it("serves the read-only maxSeverity primitive", async () => {
    const client = connect(new FakeMergeCoreBundle());
    expect(await client.call("maxSeverity", "SOFT", "HARD")).toBe("SOFT" >= "HARD" ? "SOFT" : "HARD");
  });

  it("rejects an unknown engine verb", async () => {
    const client = connect(new FakeMergeCoreBundle());
    await expect(client.call("share")).rejects.toThrow(/unknown engine method: share/);
  });
});

describe("write-lock discipline for the transpiled engine", () => {
  it("runs merge under the workspace write lock and maxSeverity without one", async () => {
    // Drive serveEngine directly so a lock manager can be injected (startMergeCoreWorker uses the host default).
    const bundle = new FakeMergeCoreBundle();
    const locks = new SerializingLocks();
    const { serveEngine } = await import("../src/runtime/host.js");
    const { createMergeCoreEngine: build, MERGE_CORE_MUTATING_METHODS } = await import("../src/runtime/engine.js");
    const [main, worker] = loopback();
    serveEngine(worker, build(bundle), {
      mutatingMethods: MERGE_CORE_MUTATING_METHODS,
      workspaceId: "ws",
      locks,
    });
    const client = new WorkspaceClient(main);

    await client.call("merge", { base: {}, local: [], incoming: [], policy: "PreferLocal" });
    expect(locks.log).toEqual(["acquire:vellum:writer:ws", "release:vellum:writer:ws"]);

    locks.log.length = 0;
    await client.call("maxSeverity", "SOFT", "HARD");
    expect(locks.log).toEqual([]); // read-only — never locked
  });

  it("serializes two concurrent merges so the workspace is never written by both at once", async () => {
    const locks = new SerializingLocks();
    const marks: string[] = [];
    const bundle: MergeCoreBundle = {
      mergeJson: () => JSON.stringify({ status: "MERGED", decisionCount: 0, mergedProject: {}, mergedPending: [] }),
      maxSeverity: (a, b) => (a >= b ? a : b),
    };
    // Wrap merge so we can observe interleaving through the lock.
    const observed = {
      merge: async (tag: unknown) => {
        marks.push(`enter:${tag}`);
        await Promise.resolve();
        marks.push(`leave:${tag}`);
        return JSON.parse(bundle.mergeJson("", "", "", "PreferLocal"));
      },
    };
    const { serveEngine } = await import("../src/runtime/host.js");
    const [main, worker] = loopback();
    serveEngine(worker, observed, { mutatingMethods: ["merge"], workspaceId: "ws", locks });
    const client = new WorkspaceClient(main);

    await Promise.all([client.call("merge", "A"), client.call("merge", "B")]);
    expect(marks).toEqual(["enter:A", "leave:A", "enter:B", "leave:B"]);
  });
});

describe("mergeCoreEngineUnderTest (the parity view of the same engine)", () => {
  it("drives the merge-parity runner, agreeing with goldens the fake reproduces", async () => {
    const bundle = new FakeMergeCoreBundle();
    const engine = mergeCoreEngineUnderTest(bundle);
    // A fixture whose expected result the fake reproduces exactly (contract check, not merge-algebra check).
    const base = { elements: [{ id: "e", type: "T" }] };
    const fixtures = [
      {
        name: "contract",
        description: "fake honours the WireCodec-JSON contract",
        policy: "PreferLocal",
        base,
        local: [],
        incoming: [{ op: "x" }],
        expected: { status: "MERGED", decisionCount: 1, mergedProject: base, mergedPending: [] },
      },
    ];
    const results = await runMergeParity(engine, fixtures);
    expect(() => assertParity(results)).not.toThrow();
  });
});
