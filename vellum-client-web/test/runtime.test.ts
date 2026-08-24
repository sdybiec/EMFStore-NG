import { describe, expect, it } from "vitest";
import { loopback } from "../src/runtime/protocol.js";
import { serveEngine, type EngineHost } from "../src/runtime/host.js";
import { WorkspaceClient } from "../src/runtime/client.js";
import { withWorkspaceWriteLock, workspaceWriteLockName, type LockManagerLike } from "../src/runtime/locks.js";

/** A fake LockManager that serializes callbacks per lock name (the property a real Web Lock provides). */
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

function connect(engine: EngineHost, options?: Parameters<typeof serveEngine>[2]): WorkspaceClient {
  const [main, worker] = loopback();
  serveEngine(worker, engine, options);
  return new WorkspaceClient(main);
}

describe("engine runtime RPC", () => {
  it("round-trips a call and its result", async () => {
    const client = connect({ headOf: (projectId, branch) => `${projectId}@${branch}:head` });
    expect(await client.call("headOf", "p", "main")).toBe("p@main:head");
  });

  it("awaits an async engine method", async () => {
    const client = connect({ commit: async () => ({ version: "v5", branch: "main", sequence: 4 }) });
    expect(await client.commit("p", "main", "v4")).toEqual({ version: "v5", branch: "main", sequence: 4 });
  });

  it("rethrows a worker-side error as a real Error with name and message", async () => {
    const client = connect({
      commit: () => {
        const err = new Error("base is stale");
        err.name = "ConflictError";
        throw err;
      },
    });
    await expect(client.commit("p", "main", "v4")).rejects.toMatchObject({
      name: "ConflictError",
      message: "base is stale",
    });
  });

  it("rejects a call to an unknown engine method", async () => {
    const client = connect({});
    await expect(client.call("nope")).rejects.toThrow(/unknown engine method: nope/);
  });

  it("resolves concurrent calls, each correlated to its own reply", async () => {
    const client = connect({ echo: (n) => n });
    const results = await Promise.all([client.call("echo", 1), client.call("echo", 2), client.call("echo", 3)]);
    expect(results).toEqual([1, 2, 3]);
  });

  it("dispose rejects in-flight calls", async () => {
    const client = connect({ slow: () => new Promise(() => {}) }); // never resolves
    const pending = client.call("slow");
    client.dispose();
    await expect(pending).rejects.toThrow(/disposed/);
  });
});

describe("workspace write lock", () => {
  it("names the lock per workspace", () => {
    expect(workspaceWriteLockName("acme")).toBe("vellum:writer:acme");
    expect(workspaceWriteLockName("acme")).not.toBe(workspaceWriteLockName("other"));
  });

  it("serializes mutating ops through the host so writers never overlap", async () => {
    const locks = new SerializingLocks();
    const marks: string[] = [];
    const engine: EngineHost = {
      commit: async (id) => {
        marks.push(`enter:${id}`);
        await Promise.resolve(); // yield — an unlocked path would interleave here
        marks.push(`leave:${id}`);
        return id;
      },
    };
    const client = connect(engine, { mutatingMethods: ["commit"], workspaceId: "ws", locks });

    // Two commits fired together must run one-at-a-time under the lock.
    await Promise.all([client.call("commit", "A"), client.call("commit", "B")]);

    expect(marks).toEqual(["enter:A", "leave:A", "enter:B", "leave:B"]);
    expect(locks.log).toEqual([
      "acquire:vellum:writer:ws",
      "release:vellum:writer:ws",
      "acquire:vellum:writer:ws",
      "release:vellum:writer:ws",
    ]);
  });

  it("does not lock a read-only op", async () => {
    const locks = new SerializingLocks();
    const client = connect({ headOf: () => "v1" }, { mutatingMethods: ["commit"], locks });
    expect(await client.call("headOf", "p", "main")).toBe("v1");
    expect(locks.log).toEqual([]); // never acquired
  });

  it("runs without cross-tab serialization when no lock manager is available", async () => {
    let ran = false;
    const result = await withWorkspaceWriteLock("ws", async () => {
      ran = true;
      return 42;
    }); // no locks injected, none on globalThis in this test host
    expect(ran).toBe(true);
    expect(result).toBe(42);
  });
});
