import { describe, expect, it } from "vitest";
import { Realtime, toWebSocketUrl } from "../src/realtime.js";
import { VellumTransport } from "../src/transport.js";
import { fixedCorrelation, mockFetch } from "./support.js";

const BASE = "https://vellum.example";

function transport(mf: ReturnType<typeof mockFetch>): VellumTransport {
  return new VellumTransport({ baseUrl: BASE, fetch: mf.fetch, correlationId: fixedCorrelation });
}

/** A stand-in for EventSource/WebSocket that just records the URL it was opened with. */
class FakeStream {
  static opened: string[] = [];
  constructor(readonly url: string) {
    FakeStream.opened.push(url);
  }
}

describe("Realtime", () => {
  it("mints a ticket bound to the project", async () => {
    const mf = mockFetch({ json: { ticket: "tkt-1", expiresInSeconds: 60 } });
    const ticket = await new Realtime(transport(mf)).mintTicket("proj");
    expect(mf.last().method).toBe("POST");
    expect(mf.last().url).toBe(`${BASE}/stream-tickets`);
    expect(mf.last().body).toEqual({ projectId: "proj" });
    expect(ticket).toEqual({ ticket: "tkt-1", expiresInSeconds: 60 });
  });

  it("mints an unbound ticket with an empty body when no project is given", async () => {
    const mf = mockFetch({ json: { ticket: "tkt-0", expiresInSeconds: 60 } });
    await new Realtime(transport(mf)).mintTicket();
    expect(mf.last().body).toEqual({});
  });

  it("opens the SSE stream with a freshly-minted ticket in the query, not the session in the path", async () => {
    FakeStream.opened = [];
    const mf = mockFetch({ json: { ticket: "tkt-es", expiresInSeconds: 60 } });
    const rt = new Realtime(transport(mf), { eventSourceFactory: (u) => new FakeStream(u) as unknown as EventSource });
    await rt.openVersionEvents("proj");
    expect(mf.last().url).toBe(`${BASE}/stream-tickets`);
    expect(FakeStream.opened).toEqual([`${BASE}/projects/proj/events?ticket=tkt-es`]);
  });

  it("opens the presence WebSocket on the ws scheme with the ticket", async () => {
    FakeStream.opened = [];
    const mf = mockFetch({ json: { ticket: "tkt-ws", expiresInSeconds: 60 } });
    const rt = new Realtime(transport(mf), { webSocketFactory: (u) => new FakeStream(u) as unknown as WebSocket });
    await rt.openPresence("proj");
    expect(FakeStream.opened).toEqual([`wss://vellum.example/presence/proj?ticket=tkt-ws`]);
  });

  it("throws a helpful error when no EventSource is available and none is injected", async () => {
    const mf = mockFetch({ json: { ticket: "t", expiresInSeconds: 60 } });
    const rt = new Realtime(transport(mf));
    await expect(rt.openVersionEvents("proj")).rejects.toThrow(/eventSourceFactory/);
  });
});

describe("toWebSocketUrl", () => {
  it("rewrites http to ws and https to wss", () => {
    expect(toWebSocketUrl("http://h/p")).toBe("ws://h/p");
    expect(toWebSocketUrl("https://h/p")).toBe("wss://h/p");
  });
});
