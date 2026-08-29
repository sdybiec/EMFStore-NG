import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { effectScope, nextTick, ref, shallowRef } from "vue";
import { VellumClient } from "@vellum/client";
import { useProjects } from "../src/useProjects.js";
import { useVersionEvents } from "../src/useVersionEvents.js";
import { usePresence } from "../src/usePresence.js";
import { useWorkspace } from "../src/useWorkspace.js";
import type { WorkspaceFacade } from "@vellum/client";

const BASE = "https://vellum.example";

class FakeEventSource {
  static instances: FakeEventSource[] = [];
  onopen: ((e: unknown) => void) | null = null;
  onmessage: ((e: { data: unknown }) => void) | null = null;
  onerror: ((e: unknown) => void) | null = null;
  closed = false;
  constructor(readonly url: string) {
    FakeEventSource.instances.push(this);
  }
  close(): void {
    this.closed = true;
  }
  emit(data: string): void {
    this.onmessage?.({ data });
  }
}

class FakeWebSocket {
  static instances: FakeWebSocket[] = [];
  readyState = 1;
  sent: string[] = [];
  closed = false;
  onopen: ((e: unknown) => void) | null = null;
  onmessage: ((e: { data: unknown }) => void) | null = null;
  onerror: ((e: unknown) => void) | null = null;
  onclose: ((e: unknown) => void) | null = null;
  constructor(readonly url: string) {
    FakeWebSocket.instances.push(this);
  }
  send(data: string): void {
    this.sent.push(data);
  }
  close(): void {
    this.closed = true;
  }
  open(): void {
    this.onopen?.({});
  }
  emit(data: string): void {
    this.onmessage?.({ data });
  }
}

function mockFetch(fail = false): typeof fetch {
  let ticket = 0;
  return (async (input: string) => {
    const path = input.slice(BASE.length).split("?")[0];
    if (path === "/projects" && fail) {
      return new Response(JSON.stringify({ error: "boom" }), { status: 500 });
    }
    const body =
      path === "/stream-tickets"
        ? { ticket: `tkt-${ticket++}`, expiresInSeconds: 60 }
        : path === "/projects"
          ? { projects: ["alpha", "beta"] }
          : {};
    return new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
  }) as unknown as typeof fetch;
}

function makeClient(fail = false): VellumClient {
  return VellumClient.open(BASE, {
    fetch: mockFetch(fail) as never,
    eventSourceFactory: (url) => new FakeEventSource(url) as unknown as EventSource,
    webSocketFactory: (url) => new FakeWebSocket(url) as unknown as WebSocket,
  });
}

const tick = () => new Promise((r) => setTimeout(r, 0));
async function waitFor(cond: () => boolean, tries = 50): Promise<void> {
  for (let i = 0; i < tries; i++) {
    if (cond()) return;
    await tick();
  }
  throw new Error("waitFor: condition never met");
}

/** Runs a composable inside a disposable effect scope, so `watch`-based cleanup fires on `stop()`. */
function inScope<T>(fn: () => T): { result: T; stop: () => void } {
  const scope = effectScope();
  const result = scope.run(fn)!;
  return { result, stop: () => scope.stop() };
}

beforeEach(() => {
  FakeEventSource.instances = [];
  FakeWebSocket.instances = [];
});
afterEach(() => {
  FakeEventSource.instances = [];
  FakeWebSocket.instances = [];
});

describe("useProjects", () => {
  it("loads the catalog on creation", async () => {
    const { result } = inScope(() => useProjects(makeClient()));
    expect(result.loading.value).toBe(true);
    await waitFor(() => result.projects.value.length > 0);
    expect(result.projects.value).toEqual(["alpha", "beta"]);
    expect(result.loading.value).toBe(false);
    expect(result.error.value).toBeNull();
  });

  it("reload re-fetches", async () => {
    const client = makeClient();
    const spy = vi.spyOn(client.projects, "listProjects");
    const { result } = inScope(() => useProjects(client));
    await waitFor(() => result.loading.value === false);
    expect(spy).toHaveBeenCalledTimes(1);
    result.reload();
    await waitFor(() => result.loading.value === false && spy.mock.calls.length === 2);
    expect(spy).toHaveBeenCalledTimes(2);
  });

  it("surfaces a load error", async () => {
    const { result } = inScope(() => useProjects(makeClient(true)));
    await waitFor(() => result.error.value !== null);
    expect(result.loading.value).toBe(false);
    expect(String((result.error.value as Error).message)).toMatch(/boom/);
  });
});

describe("useVersionEvents", () => {
  it("subscribes to nothing for a null projectId", async () => {
    const { result } = inScope(() => useVersionEvents(makeClient(), null));
    await tick();
    expect(FakeEventSource.instances).toHaveLength(0);
    expect(result.status.value).toBe("idle");
  });

  it("delivers events and calls onEvent, closing the stream when the scope stops", async () => {
    const onEvent = vi.fn();
    const { result, stop } = inScope(() => useVersionEvents(makeClient(), "proj", onEvent));

    await waitFor(() => FakeEventSource.instances.length === 1);
    const source = FakeEventSource.instances[0]!;
    source.emit(JSON.stringify({ projectId: "proj", branch: "main", version: "v9" }));

    expect(result.event.value).toEqual({ projectId: "proj", branch: "main", version: "v9" });
    expect(onEvent).toHaveBeenCalledWith({ projectId: "proj", branch: "main", version: "v9" });

    stop();
    expect(source.closed).toBe(true);
  });

  it("re-opens the stream when a reactive projectId changes", async () => {
    const projectId = ref<string | null>("one");
    const { stop } = inScope(() => useVersionEvents(makeClient(), projectId));
    await waitFor(() => FakeEventSource.instances.length === 1);

    projectId.value = "two";
    await nextTick();
    await waitFor(() => FakeEventSource.instances.length === 2);
    expect(FakeEventSource.instances[0]!.closed).toBe(true); // the old stream was closed
    stop();
  });
});

describe("usePresence", () => {
  it("tracks peers, announces, and closes when the scope stops", async () => {
    const { result, stop } = inScope(() => usePresence(makeClient(), "proj"));

    await waitFor(() => FakeWebSocket.instances.length === 1);
    const socket = FakeWebSocket.instances[0]!;
    socket.open();
    socket.emit(JSON.stringify({ t: "present", peers: [{ user: "ana", node: "n1", since: "2026-01-01T00:00:00Z" }] }));

    expect(result.peers.value).toEqual([{ user: "ana", node: "n1", since: "2026-01-01T00:00:00Z" }]);

    result.announce("n2");
    expect(socket.sent.some((f) => f.includes('"announce"') && f.includes("n2"))).toBe(true);

    stop();
    expect(socket.closed).toBe(true);
  });

  it("tracks nothing for a null projectId", async () => {
    const { result } = inScope(() => usePresence(makeClient(), null));
    await tick();
    expect(FakeWebSocket.instances).toHaveLength(0);
    expect(result.peers.value).toEqual([]);
    expect(result.status.value).toBe("idle");
  });
});

/** An in-memory stand-in for the offline `WorkspaceFacade`: models base + pending so the reads reflect the edit verbs. */
class FakeFacade {
  base: unknown;
  private pendingOps: unknown[] = [];
  version = "v0";
  calls: string[] = [];
  constructor(base: unknown = { elements: [] }) {
    this.base = base;
  }
  async project<T = unknown>(): Promise<T> {
    return { base: this.base, pending: this.pendingOps } as T;
  }
  async pending<T = unknown>(): Promise<T[]> {
    return this.pendingOps.slice() as T[];
  }
  async hasPending(): Promise<boolean> {
    return this.pendingOps.length > 0;
  }
  async baseVersion(): Promise<string> {
    return this.version;
  }
  async edit(ops: unknown[]): Promise<void> {
    this.calls.push("edit");
    this.pendingOps.push(...ops);
  }
  async commit(_message: string): Promise<{ status: string; version: string }> {
    this.calls.push("commit");
    if (this.pendingOps.length === 0) return { status: "NOTHING_TO_COMMIT", version: this.version };
    this.pendingOps = [];
    this.version = "v1";
    return { status: "COMMITTED", version: this.version };
  }
  async commitWithRebase(message: string, _policy?: string): Promise<{ phase: string; commit: unknown }> {
    this.calls.push("commitWithRebase");
    return { phase: "commit", commit: await this.commit(message) };
  }
  async update(_policy?: string): Promise<{ status: string; version: string }> {
    this.calls.push("update");
    return { status: "UP_TO_DATE", version: this.version };
  }
  async sync(message: string, policy?: string): Promise<{ phase: string; update: unknown; commit: unknown }> {
    this.calls.push("sync");
    return { phase: "commit", update: await this.update(policy), commit: await this.commit(message) };
  }
}
const asFacade = (f: FakeFacade) => f as unknown as WorkspaceFacade;

describe("useWorkspace", () => {
  it("loads the working state on creation", async () => {
    const facade = new FakeFacade({ elements: ["seed"] });
    const { result } = inScope(() => useWorkspace(asFacade(facade)));
    await waitFor(() => result.baseVersion.value !== null);
    expect(result.project.value).toEqual({ base: { elements: ["seed"] }, pending: [] });
    expect(result.hasPending.value).toBe(false);
  });

  it("holds an inert binding for a null facade and rejects its verbs", async () => {
    const { result } = inScope(() => useWorkspace(null));
    await tick();
    expect(result.project.value).toBeNull();
    expect(result.baseVersion.value).toBeNull();
    await expect(result.edit([{ op: "a" }])).rejects.toThrow(/no workspace/);
  });

  it("edit records into pending and re-reads the working state", async () => {
    const facade = new FakeFacade();
    const { result } = inScope(() => useWorkspace(asFacade(facade)));
    await waitFor(() => result.baseVersion.value !== null);
    await result.edit([{ op: "a" }]);
    expect(result.pending.value).toEqual([{ op: "a" }]);
    expect(result.hasPending.value).toBe(true);
  });

  it("commitWithRebase pushes, refreshes to the new version, and clears pending", async () => {
    const facade = new FakeFacade();
    const { result } = inScope(() => useWorkspace(asFacade(facade)));
    await waitFor(() => result.baseVersion.value !== null);
    await result.edit([{ op: "a" }]);
    const outcome = await result.commitWithRebase("m");
    expect(outcome).toEqual({ phase: "commit", commit: { status: "COMMITTED", version: "v1" } });
    expect(result.baseVersion.value).toBe("v1");
    expect(result.hasPending.value).toBe(false);
    expect(facade.calls).toContain("commitWithRebase");
  });

  it("reloads when a reactive facade ref changes", async () => {
    // `shallowRef`, not `ref`, and the compiler is the reason. `WorkspaceFacade` holds its transport and its
    // registry context in `private readonly` fields, so `ref<WorkspaceFacade | null>()` is typed
    // `Ref<UnwrapRef<WorkspaceFacade> | null, ...>` — and `UnwrapRef` walks the class into a structural type with
    // the private members gone, which is then not a `WorkspaceFacade` and not accepted here. `shallowRef` is
    // `Ref<T, T>`, so the type survives; it is also what this ought to be regardless, since deep-proxying a worker
    // handle is nothing anyone wants. This surfaced the first time these tests were typechecked at all.
    const facadeRef = shallowRef<WorkspaceFacade | null>(null);
    const { result } = inScope(() => useWorkspace(facadeRef));
    await tick();
    expect(result.baseVersion.value).toBeNull(); // inert while null

    const facade = new FakeFacade({ elements: ["opened"] });
    facadeRef.value = asFacade(facade);
    await waitFor(() => result.baseVersion.value !== null);
    expect(result.project.value).toEqual({ base: { elements: ["opened"] }, pending: [] });
  });

  it("surfaces a verb error and clears busy", async () => {
    const facade = new FakeFacade();
    facade.edit = async () => {
      throw new Error("record boom");
    };
    const { result } = inScope(() => useWorkspace(asFacade(facade)));
    await waitFor(() => result.baseVersion.value !== null);
    await expect(result.edit([{ op: "a" }])).rejects.toThrow("record boom");
    expect(result.error.value).toBeInstanceOf(Error);
    expect(result.busy.value).toBe(false);
  });

  it("refresh re-reads without a mutation (the version-event auto-update path)", async () => {
    const facade = new FakeFacade();
    const { result } = inScope(() => useWorkspace(asFacade(facade)));
    await waitFor(() => result.baseVersion.value !== null);
    facade.version = "v5"; // a remote commit advanced the workspace out of band
    await result.refresh();
    expect(result.baseVersion.value).toBe("v5");
  });
});
