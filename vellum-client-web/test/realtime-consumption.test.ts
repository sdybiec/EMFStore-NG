import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { Realtime } from "../src/realtime.js";
import { VellumTransport } from "../src/transport.js";
import { VersionEventStream, type VersionEvent } from "../src/realtime/events.js";
import { PresenceSession, type Peer } from "../src/realtime/presence.js";
import { backoffDelay, exhausted, type Scheduler } from "../src/realtime/reconnect.js";
import { mockFetch } from "./support.js";

const BASE = "https://vellum.example";

/** Drains pending microtasks + the ticket-mint (a macrotask boundary). */
const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

/** A backoff scheduler whose timers fire only when the test says so. */
class ManualScheduler implements Scheduler {
  tasks: Array<{ fn: () => void; ms: number }> = [];
  setTimeout(fn: () => void, ms: number): unknown {
    const task = { fn, ms };
    this.tasks.push(task);
    return task;
  }
  clearTimeout(handle: unknown): void {
    this.tasks = this.tasks.filter((t) => t !== handle);
  }
  async fireNext(): Promise<void> {
    const task = this.tasks.shift();
    task?.fn();
    await flush();
  }
}

class FakeEventSource {
  static instances: FakeEventSource[] = [];
  onopen: ((event: unknown) => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onerror: ((event: unknown) => void) | null = null;
  closed = false;
  /**
   * Named-event listeners. Present because `VersionEventStream` registers for the server's `revoked` / `expired`
   * frames, which the SSE spec delivers here and never to `onmessage` — this fake had none, so the client could not
   * have read those frames even if it had tried, and for a long time it did not. A double shaped to the members a
   * client already uses cannot report that the client uses too few.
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
  open(): void {
    this.onopen?.({});
  }
  emit(data: string): void {
    this.onmessage?.({ data });
  }
  fail(): void {
    this.onerror?.({});
  }
}

class FakeWebSocket {
  static instances: FakeWebSocket[] = [];
  readyState = 0; // CONNECTING until open
  sent: string[] = [];
  closed = false;
  onopen: ((event: unknown) => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onerror: ((event: unknown) => void) | null = null;
  onclose: ((event: unknown) => void) | null = null;
  constructor(readonly url: string) {
    FakeWebSocket.instances.push(this);
  }
  send(data: string): void {
    this.sent.push(data);
  }
  close(): void {
    this.closed = true;
    this.readyState = 3;
  }
  open(): void {
    this.readyState = 1; // OPEN
    this.onopen?.({});
  }
  emit(data: string): void {
    this.onmessage?.({ data });
  }
  fail(): void {
    this.onerror?.({});
  }
}

function realtime(kind: "es" | "ws"): Realtime {
  let n = 0;
  const mf = mockFetch(() => ({ json: { ticket: `tkt-${n++}`, expiresInSeconds: 60 } }));
  const transport = new VellumTransport({ baseUrl: BASE, fetch: mf.fetch });
  return kind === "es"
    ? new Realtime(transport, { eventSourceFactory: (url) => new FakeEventSource(url) as unknown as EventSource })
    : new Realtime(transport, { webSocketFactory: (url) => new FakeWebSocket(url) as unknown as WebSocket });
}

beforeEach(() => {
  FakeEventSource.instances = [];
  FakeWebSocket.instances = [];
});
afterEach(() => {
  FakeEventSource.instances = [];
  FakeWebSocket.instances = [];
});

describe("backoff", () => {
  it("first reconnect is immediate, then capped exponential", () => {
    expect(backoffDelay(0)).toBe(0);
    expect(backoffDelay(1)).toBe(500);
    expect(backoffDelay(2)).toBe(1000);
    expect(backoffDelay(100)).toBe(30_000); // capped
    expect(backoffDelay(3, { baseMillis: 100, maxMillis: 250 })).toBe(250);
  });
  it("exhausts after maxAttempts", () => {
    expect(exhausted(1, { maxAttempts: 2 })).toBe(false);
    expect(exhausted(2, { maxAttempts: 2 })).toBe(true);
  });
});

describe("VersionEventStream", () => {
  it("delivers parsed version events", async () => {
    const events: VersionEvent[] = [];
    const stream = VersionEventStream.open(realtime("es"), "proj", { onEvent: (e) => events.push(e) });
    await flush();
    const es = FakeEventSource.instances[0]!;
    es.open();
    es.emit(JSON.stringify({ projectId: "proj", branch: "main", version: "v7" }));
    expect(events).toEqual([{ projectId: "proj", branch: "main", version: "v7" }]);
    stream.close();
  });

  it("reconnects with a freshly-minted ticket on a drop", async () => {
    const scheduler = new ManualScheduler();
    const statuses: string[] = [];
    const stream = VersionEventStream.open(realtime("es"), "proj", {
      onEvent: () => {},
      onStatus: (s) => statuses.push(s),
      scheduler,
    });
    await flush();
    const first = FakeEventSource.instances[0]!;
    first.open();
    first.fail(); // the stream drops

    expect(scheduler.tasks).toHaveLength(1);
    expect(scheduler.tasks[0]!.ms).toBe(0); // first reconnect immediate
    await scheduler.fireNext();

    expect(FakeEventSource.instances).toHaveLength(2); // a new connection (new ticket)
    expect(first.closed).toBe(true);
    expect(FakeEventSource.instances[1]!.url).toContain("ticket=tkt-1"); // the second ticket
    expect(statuses).toContain("open");
    expect(statuses).toContain("reconnecting");
    stream.close();
  });

  it("gives up after the retry budget and reports closed", async () => {
    const scheduler = new ManualScheduler();
    const statuses: string[] = [];
    const stream = VersionEventStream.open(realtime("es"), "proj", {
      onEvent: () => {},
      onStatus: (s) => statuses.push(s),
      backoff: { maxAttempts: 1 },
      scheduler,
    });
    await flush();
    FakeEventSource.instances[0]!.fail(); // first drop → one reconnect scheduled
    await scheduler.fireNext();
    FakeEventSource.instances[1]!.fail(); // second drop → retry budget spent → close
    expect(statuses[statuses.length - 1]).toBe("closed");
    stream.close();
  });

  it("stops reconnecting once closed", async () => {
    const scheduler = new ManualScheduler();
    const stream = VersionEventStream.open(realtime("es"), "proj", { onEvent: () => {}, scheduler });
    await flush();
    const es = FakeEventSource.instances[0]!;
    stream.close();
    expect(es.closed).toBe(true);
    es.fail(); // after close — must not schedule a reconnect
    expect(scheduler.tasks).toHaveLength(0);
  });

  it("drops a malformed frame without failing the stream", async () => {
    const events: VersionEvent[] = [];
    const errors: unknown[] = [];
    const stream = VersionEventStream.open(realtime("es"), "proj", {
      onEvent: (e) => events.push(e),
      onError: (e) => errors.push(e),
    });
    await flush();
    const es = FakeEventSource.instances[0]!;
    es.emit("not json{");
    es.emit(JSON.stringify({ projectId: "proj", branch: "main", version: "v1" }));
    expect(errors).toHaveLength(1);
    expect(events).toHaveLength(1); // the good frame still delivered
    stream.close();
  });
});

describe("PresenceSession", () => {
  it("tracks the peer snapshot for the also-here decoration", async () => {
    const snapshots: Peer[][] = [];
    const session = PresenceSession.open(realtime("ws"), "proj", { onPeers: (p) => snapshots.push(p) });
    await flush();
    const ws = FakeWebSocket.instances[0]!;
    ws.open();
    ws.emit(JSON.stringify({ t: "present", peers: [{ user: "ana", node: "n1", since: "2026-01-01T00:00:00Z" }] }));
    expect(session.peers()).toEqual([{ user: "ana", node: "n1", since: "2026-01-01T00:00:00Z" }]);
    expect(snapshots).toHaveLength(1);
    session.close();
  });

  it("sends announce/withdraw/ping frames when open", async () => {
    const session = PresenceSession.open(realtime("ws"), "proj", { onPeers: () => {}, now: () => "2026-02-02T00:00:00Z" });
    await flush();
    const ws = FakeWebSocket.instances[0]!;
    ws.open();
    session.announce("node-9");
    session.ping();
    session.withdraw();
    expect(ws.sent).toEqual([
      JSON.stringify({ t: "announce", node: "node-9", since: "2026-02-02T00:00:00Z" }),
      JSON.stringify({ t: "ping" }),
      JSON.stringify({ t: "withdraw" }),
    ]);
    session.close();
  });

  it("drops a send while disconnected but re-announces on reconnect", async () => {
    const scheduler = new ManualScheduler();
    const session = PresenceSession.open(realtime("ws"), "proj", {
      onPeers: () => {},
      scheduler,
      now: () => "2026-03-03T00:00:00Z",
    });
    await flush();
    const first = FakeWebSocket.instances[0]!;
    // announce before the socket is OPEN → advisory drop, but remembered
    session.announce("node-1");
    expect(first.sent).toEqual([]);
    first.open();
    expect(first.sent).toEqual([JSON.stringify({ t: "announce", node: "node-1", since: "2026-03-03T00:00:00Z" })]);

    first.fail(); // drop → reconnect
    await scheduler.fireNext();
    const second = FakeWebSocket.instances[1]!;
    second.open(); // on the fresh socket, the local position is re-announced
    expect(second.sent).toEqual([JSON.stringify({ t: "announce", node: "node-1", since: "2026-03-03T00:00:00Z" })]);
    session.close();
  });

  it("clears local presence on close and stops reconnecting", async () => {
    const scheduler = new ManualScheduler();
    const session = PresenceSession.open(realtime("ws"), "proj", { onPeers: () => {}, scheduler });
    await flush();
    const ws = FakeWebSocket.instances[0]!;
    ws.open();
    session.close();
    expect(ws.closed).toBe(true);
    ws.fail();
    expect(scheduler.tasks).toHaveLength(0);
  });
});
