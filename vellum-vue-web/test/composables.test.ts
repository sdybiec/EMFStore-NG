import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { effectScope, nextTick, ref } from "vue";
import { VellumClient } from "@vellum/client";
import { useProjects } from "../src/useProjects.js";
import { useVersionEvents } from "../src/useVersionEvents.js";
import { usePresence } from "../src/usePresence.js";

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
