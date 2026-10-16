import { describe, expect, it } from "vitest";
import { loopback } from "../src/runtime/protocol.js";
import { WorkspaceClient } from "../src/runtime/client.js";
import { type LockManagerLike } from "../src/runtime/locks.js";
import { startMergeCoreWorker, startWorkspaceSessionWorker } from "../src/runtime/worker.js";
import {
  createMergeCoreEngine,
  mergeCoreEngineUnderTest,
  resolveMergeCoreBundle,
  MERGE_CORE_NAMESPACE,
  type MergeCoreBundle,
  type WorkspaceSession,
} from "../src/runtime/engine.js";
import { runMergeParity, assertParity } from "../src/parity/runner.js";

/**
 * A faithful stand-in for the transpiled `MergeCoreBundle`: it honours the *contract* (JSON strings across the boundary,
 * `{status, decisionCount, mergedProject, mergedPending}` back) without the real merge algebra — which the
 * `vellum-engine-mergecore` parity harness exercises against the true transpiled bundle. It records the raw arguments it
 * receives so the marshalling can be asserted.
 */
class FakeMergeCoreBundle implements MergeCoreBundle {

  /** A fake, deterministic digest — see `FakeBundle.digestJson`; the `fake:` prefix keeps it from passing as real. */
  digestJson(projectJson: string): string {
    const text = this.canonicalFormJson(projectJson);
    let h = 0;
    for (let i = 0; i < text.length; i++) {
      h = (Math.imul(h, 31) + text.charCodeAt(i)) | 0;
    }
    return `fake:${(h >>> 0).toString(16).padStart(8, "0")}`;
  }

  canonicalFormJson(projectJson: string): string {
    const sortKeys = (v: unknown): unknown => {
      if (Array.isArray(v)) return v.map(sortKeys);
      if (v === null || typeof v !== "object") return v;
      const o = v as Record<string, unknown>;
      return Object.fromEntries(Object.keys(o).sort().map((k) => [k, sortKeys(o[k])]));
    };
    return JSON.stringify(sortKeys(JSON.parse(projectJson)));
  }

  /**
   * Not implemented: this fake exists for the merge/sync verbs and conformance is not one of them.
   *
   * <p>Throwing rather than answering `{"violations":[]}`, for the reason the fake digest carries a `fake:`
   * prefix: a double that silently reports a model conformant is worse than one that cannot answer at all. A
   * test that needs real verdicts uses the parity corpus against the transpiled bundle, or a validator built
   * over a real schema.
   */
  validateJson(): string {
    throw new Error("this fake engine does not validate conformance; see run-parity-conformance.mjs");
  }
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

  openSession(baseJson: string, _projectId: string, baseVersion: string): WorkspaceSession {
    return new FakeWorkspaceSession(baseJson, baseVersion);
  }
}

/**
 * A faithful stand-in for the transpiled `WorkspaceSession`: it honours the contract (WireCodec-JSON strings across the
 * boundary, base state + pending + version, rebase-on-merge) without the real engine — which the
 * `run-parity-session.mjs` harness exercises against the true transpiled session. Records the args it receives.
 */
class FakeWorkspaceSession implements WorkspaceSession {
  readonly recorded: string[] = [];
  private base: unknown;
  private pendingOps: unknown[] = [];
  private version: string;

  constructor(baseJson: string, baseVersion: string) {
    this.base = JSON.parse(baseJson);
    this.version = baseVersion;
  }

  recordAll(opsJson: string): void {
    this.recorded.push(opsJson);
    this.pendingOps.push(...(JSON.parse(opsJson) as unknown[]));
  }

  applyIncoming(incomingJson: string, policy: string, headVersion: string): string {
    const incoming = JSON.parse(incomingJson) as unknown[];
    const aborted = policy === "AbortOnHardConflict";
    if (!aborted) {
      this.pendingOps = incoming; // rebase: pending becomes the merged ops
      this.version = headVersion;
    }
    return JSON.stringify({
      status: aborted ? "ABORTED" : "MERGED",
      decisionCount: incoming.length,
      mergedProject: this.base,
      mergedPending: this.pendingOps,
    });
  }

  project(): string {
    return JSON.stringify(this.base);
  }
  pending(): string {
    return JSON.stringify(this.pendingOps);
  }
  baseVersion(): string {
    return this.version;
  }
  hasPending(): boolean {
    return this.pendingOps.length > 0;
  }
  /**
   * The six members this "faithful stand-in" was missing.
   *
   * The class has declared `implements WorkspaceSession` since it was written, and the doc comment above claims it
   * honours the contract — but no test file in this package was ever typechecked (`tsconfig.json` includes only
   * `src`, and vitest strips types with esbuild rather than checking them), so the declaration asserted nothing.
   * A stand-in missing `conflicts` and `resolve` cannot fail code that never calls them, and cannot notice code
   * that should.
   */
  previewIncoming(incomingJson: string, policy: string): string {
    this.recorded.push(`previewIncoming:${policy}`);
    return JSON.stringify({ status: "CLEAN", decisionCount: 0, incoming: JSON.parse(incomingJson) });
  }

  conflicts(): string {
    this.recorded.push("conflicts");
    return JSON.stringify({ clusters: [] });
  }

  resolve(policy: string): string {
    this.recorded.push(`resolve:${policy}`);
    return JSON.stringify({ status: "MERGED", decisionCount: 0 });
  }

  baseProject(): string {
    return JSON.stringify(this.base);
  }

  changePackageJson(author: string, message: string): string {
    return JSON.stringify({ operations: this.pendingOps, logMessage: { author, timestamp: null, message } });
  }

  markCommitted(newVersion: string): void {
    this.recorded.push(`markCommitted:${newVersion}`);
    this.pendingOps = [];
    this.version = newVersion;
  }

  revert(): void {
    this.pendingOps = [];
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
      // This test only exercises merging, but a `MergeCoreBundle` opens sessions too, and a literal that omits the
      // verb is not one — a distinction the compiler makes only now that these files are typechecked at all.
      openSession: () => {
        throw new Error("this bundle is for the merge path; no test here opens a session");
      },
      // Same reasoning, and the same compiler pointing it out again when the digest verbs were added.
      digestJson: () => {
        throw new Error("this bundle is for the merge path; no test here digests");
      },
      canonicalFormJson: () => {
        throw new Error("this bundle is for the merge path; no test here digests");
      },
      // And a third time, for conformance (ADR 0019 slice 6). Each of these is the compiler refusing to let a
      // literal claim a contract it does not implement -- which is the whole value of typechecking the fakes.
      validateJson: () => {
        throw new Error("this bundle is for the merge path; no test here validates conformance");
      },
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

describe("workspace session over the worker runtime (broadened sync-loop verbs)", () => {
  function openSessionClient(bundle: MergeCoreBundle, base: unknown): WorkspaceClient {
    const [main, worker] = loopback();
    startWorkspaceSessionWorker({ endpoint: worker, bundle, projectId: "p", base, baseVersion: "v0" });
    return new WorkspaceClient(main);
  }

  it("drives the edit → reconcile loop across the RPC boundary", async () => {
    const base = { elements: [{ id: "book", type: "Book" }] };
    const client = openSessionClient(new FakeMergeCoreBundle(), base);

    expect(await client.call("baseVersion")).toBe("v0");
    expect(await client.call("hasPending")).toBe(false);

    await client.call("recordAll", [{ op: "attribute", element: "book" }]);
    expect(await client.call("hasPending")).toBe(true);
    expect(await client.call("pending")).toEqual([{ op: "attribute", element: "book" }]);

    const merged = (await client.call("applyIncoming", [{ op: "x" }, { op: "y" }], "PreferLocal", "v1")) as {
      status: string;
      decisionCount: number;
    };
    expect(merged.status).toBe("MERGED");
    expect(merged.decisionCount).toBe(2);
    expect(await client.call("baseVersion")).toBe("v1"); // rebased onto head
    expect(await client.call("project")).toEqual(base);
  });

  it("leaves the workspace anchored when the reconcile aborts", async () => {
    const base = { elements: [] };
    const client = openSessionClient(new FakeMergeCoreBundle(), base);
    await client.call("recordAll", [{ op: "attribute", element: "book" }]);
    const out = (await client.call("applyIncoming", [{ op: "x" }], "AbortOnHardConflict", "v9")) as { status: string };
    expect(out.status).toBe("ABORTED");
    expect(await client.call("baseVersion")).toBe("v0"); // untouched
    expect(await client.call("hasPending")).toBe(true); // local edits kept
  });

  it("runs the mutating verbs under the workspace write lock and reads without one", async () => {
    const locks = new SerializingLocks();
    const { serveEngine } = await import("../src/runtime/host.js");
    const { createWorkspaceSessionEngine, openWorkspaceSession, WORKSPACE_SESSION_MUTATING_METHODS } = await import(
      "../src/runtime/engine.js"
    );
    const session = openWorkspaceSession(new FakeMergeCoreBundle(), "p", { elements: [] }, "v0");
    const [main, worker] = loopback();
    serveEngine(worker, createWorkspaceSessionEngine(session), {
      mutatingMethods: WORKSPACE_SESSION_MUTATING_METHODS,
      workspaceId: "p",
      locks,
    });
    const client = new WorkspaceClient(main);

    await client.call("recordAll", [{ op: "a" }]);
    await client.call("applyIncoming", [{ op: "b" }], "PreferLocal", "v1");
    await client.call("revert");
    expect(locks.log.filter((e) => e === "acquire:vellum:writer:p")).toHaveLength(3); // three mutations, three locks

    locks.log.length = 0;
    await client.call("project");
    await client.call("pending");
    await client.call("baseVersion");
    await client.call("hasPending");
    expect(locks.log).toEqual([]); // four reads, no lock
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
