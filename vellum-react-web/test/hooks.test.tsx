import { act, render, renderHook, waitFor } from "@testing-library/react";
import { createElement, type ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { VellumClient } from "@vellum/client";
import { VellumProvider, useProjects, usePresence, useVellumClient, useVersionEvents, useWorkspace } from "../src/index.js";
import type { WorkspaceFacade } from "@vellum/client";

const BASE = "https://vellum.example";

class FakeEventSource {
  static instances: FakeEventSource[] = [];
  onopen: ((e: unknown) => void) | null = null;
  onmessage: ((e: { data: unknown }) => void) | null = null;
  onerror: ((e: unknown) => void) | null = null;
  closed = false;
  /**
   * Named-event listeners. `VersionEventStream` registers for the server's `revoked` / `expired` frames, which the
   * SSE spec delivers here and never to `onmessage`. This fake had none — and a fake missing a member the client
   * calls does not fail loudly; the call throws inside the connect path, is caught as a connection error, and
   * shows up as an unexplained extra reconnect.
   */
  readonly listeners = new Map<string, Set<(event: unknown) => void>>();
  constructor(readonly url: string) {
    FakeEventSource.instances.push(this);
  }
  addEventListener(type: string, handler: (event: unknown) => void): void {
    let held = this.listeners.get(type);
    if (!held) this.listeners.set(type, (held = new Set()));
    held.add(handler);
  }

  removeEventListener(type: string, handler: (event: unknown) => void): void {
    this.listeners.get(type)?.delete(handler);
  }

  /** Delivers a **named** frame, which reaches only its own listeners — never `onmessage`. */
  emitNamed(type: string, data: string): void {
    for (const handler of this.listeners.get(type) ?? []) handler({ data, type });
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
  addEventListener(type: string, handler: (event: unknown) => void): void {
    let held = this.listeners.get(type);
    if (!held) this.listeners.set(type, (held = new Set()));
    held.add(handler);
  }

  removeEventListener(type: string, handler: (event: unknown) => void): void {
    this.listeners.get(type)?.delete(handler);
  }

  /** Delivers a **named** frame, which reaches only its own listeners — never `onmessage`. */
  emitNamed(type: string, data: string): void {
    for (const handler of this.listeners.get(type) ?? []) handler({ data, type });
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

/** A mock fetch that answers the ticket mint and a projects listing. */
function mockFetch(): typeof fetch {
  let ticket = 0;
  return (async (input: string, init?: RequestInit) => {
    const path = input.slice(BASE.length).split("?")[0];
    const body =
      path === "/stream-tickets"
        ? { ticket: `tkt-${ticket++}`, expiresInSeconds: 60 }
        : path === "/projects"
          ? { projects: ["alpha", "beta"] }
          : {};
    return new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
  }) as unknown as typeof fetch;
}

function makeClient(): VellumClient {
  return VellumClient.open(BASE, {
    fetch: mockFetch() as never,
    eventSourceFactory: (url) => new FakeEventSource(url) as unknown as EventSource,
    webSocketFactory: (url) => new FakeWebSocket(url) as unknown as WebSocket,
  });
}

function wrapper(client: VellumClient) {
  return ({ children }: { children: ReactNode }) => createElement(VellumProvider, { client, children });
}

beforeEach(() => {
  FakeEventSource.instances = [];
  FakeWebSocket.instances = [];
});
afterEach(() => {
  FakeEventSource.instances = [];
  FakeWebSocket.instances = [];
});

describe("useVellumClient", () => {
  it("throws when used outside a provider", () => {
    expect(() => renderHook(() => useVellumClient())).toThrow(/VellumProvider/);
  });
  it("returns the provided client", () => {
    const client = makeClient();
    const { result } = renderHook(() => useVellumClient(), { wrapper: wrapper(client) });
    expect(result.current).toBe(client);
  });
});

describe("useVersionEvents", () => {
  it("delivers version events and closes the stream on unmount", async () => {
    const client = makeClient();
    const { result, unmount } = renderHook(() => useVersionEvents("proj"), { wrapper: wrapper(client) });

    await waitFor(() => expect(FakeEventSource.instances).toHaveLength(1));
    const source = FakeEventSource.instances[0]!;
    act(() => source.emit(JSON.stringify({ projectId: "proj", branch: "main", version: "v9" })));
    expect(result.current.event).toEqual({ projectId: "proj", branch: "main", version: "v9" });

    unmount();
    expect(source.closed).toBe(true);
  });

  it("subscribes to nothing for a null projectId", () => {
    const client = makeClient();
    const { result } = renderHook(() => useVersionEvents(null), { wrapper: wrapper(client) });
    expect(FakeEventSource.instances).toHaveLength(0);
    expect(result.current.status).toBe("idle");
  });
});

describe("usePresence", () => {
  it("tracks the peer snapshot and closes on unmount", async () => {
    const client = makeClient();
    const { result, unmount } = renderHook(() => usePresence("proj"), { wrapper: wrapper(client) });

    await waitFor(() => expect(FakeWebSocket.instances).toHaveLength(1));
    const socket = FakeWebSocket.instances[0]!;
    act(() => socket.open());
    act(() => socket.emit(JSON.stringify({ t: "present", peers: [{ user: "ana", node: "n1", since: "2026-01-01T00:00:00Z" }] })));
    expect(result.current.peers).toEqual([{ user: "ana", node: "n1", since: "2026-01-01T00:00:00Z" }]);

    act(() => result.current.announce("n2"));
    expect(socket.sent.some((f) => f.includes('"announce"') && f.includes("n2"))).toBe(true);

    unmount();
    expect(socket.closed).toBe(true);
  });
});

describe("useProjects", () => {
  it("loads the project catalog on mount", async () => {
    const client = makeClient();
    const { result } = renderHook(() => useProjects(), { wrapper: wrapper(client) });
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.projects).toEqual(["alpha", "beta"]);
    expect(result.current.error).toBeNull();
  });
});

/**
 * A minimal in-memory stand-in for the offline `WorkspaceFacade`: it models base + pending so the working reads
 * (`project` / `pending` / `hasPending` / `baseVersion`) reflect the edit verbs, without a worker or the real engine.
 */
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
  async commitWithRebase(_message: string, _policy?: string): Promise<{ phase: string; commit: { status: string; version: string } }> {
    this.calls.push("commitWithRebase");
    const commit = await this.commit(_message);
    return { phase: "commit", commit };
  }
  async update(_policy?: string): Promise<{ status: string; version: string }> {
    this.calls.push("update");
    return { status: "UP_TO_DATE", version: this.version };
  }
  async sync(message: string, policy?: string): Promise<{ phase: string; update: unknown; commit?: unknown }> {
    this.calls.push("sync");
    const update = await this.update(policy);
    const commit = await this.commit(message);
    return { phase: "commit", update, commit };
  }
}
const asFacade = (f: FakeFacade) => f as unknown as WorkspaceFacade;

describe("useWorkspace", () => {
  it("loads the working state once the facade is given", async () => {
    const facade = new FakeFacade({ elements: ["seed"] });
    const { result } = renderHook(() => useWorkspace(asFacade(facade)));
    await waitFor(() => expect(result.current.baseVersion).toBe("v0"));
    expect(result.current.project).toEqual({ base: { elements: ["seed"] }, pending: [] });
    expect(result.current.hasPending).toBe(false);
  });

  it("holds an inert binding for a null facade", () => {
    const { result } = renderHook(() => useWorkspace(null));
    expect(result.current.project).toBeNull();
    expect(result.current.baseVersion).toBeNull();
    expect(result.current.pending).toEqual([]);
    expect(result.current.hasPending).toBe(false);
  });

  it("edit records into pending and re-reads the working state", async () => {
    const facade = new FakeFacade();
    const { result } = renderHook(() => useWorkspace(asFacade(facade)));
    await waitFor(() => expect(result.current.baseVersion).toBe("v0"));

    await act(async () => {
      await result.current.edit([{ op: "a" }]);
    });
    expect(result.current.pending).toEqual([{ op: "a" }]);
    expect(result.current.hasPending).toBe(true);
  });

  it("commitWithRebase pushes, refreshes to the new version, and clears pending", async () => {
    const facade = new FakeFacade();
    const { result } = renderHook(() => useWorkspace(asFacade(facade)));
    await waitFor(() => expect(result.current.baseVersion).toBe("v0"));

    await act(async () => {
      await result.current.edit([{ op: "a" }]);
    });
    let outcome: unknown;
    await act(async () => {
      outcome = await result.current.commitWithRebase("m");
    });
    expect(outcome).toEqual({ phase: "commit", commit: { status: "COMMITTED", version: "v1" } });
    expect(result.current.baseVersion).toBe("v1"); // refreshed after the mutation
    expect(result.current.hasPending).toBe(false);
    expect(facade.calls).toContain("commitWithRebase");
  });

  it("surfaces a verb error and clears busy", async () => {
    const facade = new FakeFacade();
    facade.edit = async () => {
      throw new Error("record failed");
    };
    const { result } = renderHook(() => useWorkspace(asFacade(facade)));
    await waitFor(() => expect(result.current.baseVersion).toBe("v0"));

    await act(async () => {
      await expect(result.current.edit([{ op: "a" }])).rejects.toThrow("record failed");
    });
    expect(result.current.error).toBeInstanceOf(Error);
    expect(result.current.busy).toBe(false);
  });

  it("refresh re-reads without a mutation (the version-event auto-update path)", async () => {
    const facade = new FakeFacade();
    const { result } = renderHook(() => useWorkspace(asFacade(facade)));
    await waitFor(() => expect(result.current.baseVersion).toBe("v0"));

    facade.version = "v5"; // a remote commit advanced the workspace out of band
    await act(async () => {
      await result.current.refresh();
    });
    expect(result.current.baseVersion).toBe("v5");
  });
});

describe("VellumProvider", () => {
  it("renders its children", () => {
    const client = makeClient();
    const { container } = render(
      createElement(VellumProvider, { client, children: createElement("span", null, "ok") }),
    );
    expect(container.textContent).toBe("ok");
  });
});
