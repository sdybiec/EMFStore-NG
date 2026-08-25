import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { get } from "svelte/store";
import { VellumClient } from "@vellum/client";
import type { VersionEvent } from "@vellum/client";
import { projectsStore } from "../src/projects.js";
import { versionEventsStore } from "../src/versionEvents.js";
import { presenceStore } from "../src/presence.js";
import type { ProjectsState, PresenceState, VersionEventsState } from "../src/index.js";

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

/** A scripted fetch answering the ticket mint and the projects listing. */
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

beforeEach(() => {
  FakeEventSource.instances = [];
  FakeWebSocket.instances = [];
});
afterEach(() => {
  FakeEventSource.instances = [];
  FakeWebSocket.instances = [];
});

describe("projectsStore", () => {
  it("loads the catalog on first subscribe", async () => {
    const store = projectsStore(makeClient());
    const seen: ProjectsState[] = [];
    const unsub = store.subscribe((s) => seen.push(s));
    expect(seen[0]).toEqual({ projects: [], loading: true, error: null }); // initial + load kicks off synchronously
    await waitFor(() => get(store).projects.length > 0);
    expect(get(store)).toEqual({ projects: ["alpha", "beta"], loading: false, error: null });
    unsub();
  });

  it("does not fetch until subscribed", async () => {
    const client = makeClient();
    const spy = vi.spyOn(client.projects, "listProjects");
    projectsStore(client);
    await tick();
    expect(spy).not.toHaveBeenCalled();
  });

  it("reload re-fetches", async () => {
    const client = makeClient();
    const spy = vi.spyOn(client.projects, "listProjects");
    const store = projectsStore(client);
    const unsub = store.subscribe(() => {});
    await waitFor(() => get(store).loading === false);
    expect(spy).toHaveBeenCalledTimes(1);
    store.reload();
    await waitFor(() => get(store).loading === false && spy.mock.calls.length === 2);
    expect(spy).toHaveBeenCalledTimes(2);
    unsub();
  });

  it("surfaces a load error", async () => {
    const store = projectsStore(makeClient(true));
    const unsub = store.subscribe(() => {});
    await waitFor(() => get(store).error !== null);
    expect(get(store).loading).toBe(false);
    expect(String((get(store).error as Error).message)).toMatch(/boom/);
    unsub();
  });
});

describe("versionEventsStore", () => {
  it("subscribes to nothing for a null projectId", async () => {
    const store = versionEventsStore(makeClient(), null);
    const unsub = store.subscribe(() => {});
    await tick();
    expect(FakeEventSource.instances).toHaveLength(0);
    expect(get(store).status).toBe("idle");
    unsub();
  });

  it("delivers events and calls onEvent, closing the stream on unsubscribe", async () => {
    const onEvent = vi.fn();
    const store = versionEventsStore(makeClient(), "proj", onEvent);
    const seen: VersionEventsState[] = [];
    const unsub = store.subscribe((s) => seen.push(s));

    await waitFor(() => FakeEventSource.instances.length === 1);
    const source = FakeEventSource.instances[0]!;
    source.emit(JSON.stringify({ projectId: "proj", branch: "main", version: "v9" }));

    expect(get(store).event).toEqual({ projectId: "proj", branch: "main", version: "v9" });
    expect(onEvent).toHaveBeenCalledWith({ projectId: "proj", branch: "main", version: "v9" });

    unsub();
    expect(source.closed).toBe(true);
  });
});

describe("presenceStore", () => {
  it("tracks peers, announces, and closes on unsubscribe", async () => {
    const store = presenceStore(makeClient(), "proj");
    const seen: PresenceState[] = [];
    const unsub = store.subscribe((s) => seen.push(s));

    await waitFor(() => FakeWebSocket.instances.length === 1);
    const socket = FakeWebSocket.instances[0]!;
    socket.open();
    socket.emit(JSON.stringify({ t: "present", peers: [{ user: "ana", node: "n1", since: "2026-01-01T00:00:00Z" }] }));

    expect(get(store).peers).toEqual([{ user: "ana", node: "n1", since: "2026-01-01T00:00:00Z" }]);

    store.announce("n2");
    expect(socket.sent.some((f) => f.includes('"announce"') && f.includes("n2"))).toBe(true);

    unsub();
    expect(socket.closed).toBe(true);
  });

  it("tracks nothing for a null projectId", async () => {
    const store = presenceStore(makeClient(), null);
    const unsub = store.subscribe(() => {});
    await tick();
    expect(FakeWebSocket.instances).toHaveLength(0);
    expect(get(store)).toEqual({ peers: [], status: "idle" });
    unsub();
  });
});
