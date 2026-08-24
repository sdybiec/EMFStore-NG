import { act, render, renderHook, waitFor } from "@testing-library/react";
import { createElement, type ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { VellumClient } from "@vellum/client";
import { VellumProvider, useProjects, usePresence, useVellumClient, useVersionEvents } from "../src/index.js";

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

describe("VellumProvider", () => {
  it("renders its children", () => {
    const client = makeClient();
    const { container } = render(
      createElement(VellumProvider, { client, children: createElement("span", null, "ok") }),
    );
    expect(container.textContent).toBe("ok");
  });
});
