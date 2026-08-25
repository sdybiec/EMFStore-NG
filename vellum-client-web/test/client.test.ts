import { describe, expect, it } from "vitest";
import { VellumClient } from "../src/client.js";
import { fixedCorrelation, mockFetch, type Captured, type Reply } from "./support.js";

const BASE = "https://vellum.example";

function open(mf: ReturnType<typeof mockFetch>): VellumClient {
  return VellumClient.open(BASE, { fetch: mf.fetch, correlationId: fixedCorrelation });
}

describe("VellumClient", () => {
  it("logs in, stores the session, and sends it on the next gateway call", async () => {
    const mf = mockFetch((call: Captured): Reply => {
      const path = call.url.slice(BASE.length).split("?")[0];
      if (path === "/login") return { json: { sessionId: "sess-xyz" } };
      if (path === "/projects") return { json: { projects: ["p"] } };
      throw new Error(`unexpected ${path}`);
    });
    const client = open(mf);
    const session = await client.login("alice", "pw");
    expect(session).toBe("sess-xyz");
    expect(client.session()).toBe("sess-xyz");
    expect(mf.calls[0]?.body).toEqual({ username: "alice", password: "pw" });

    await client.projects.listProjects();
    expect(mf.last().headers["X-Session-Id"]).toBe("sess-xyz");
  });

  it("clears the session on logout even if the network call fails", async () => {
    const mf = mockFetch((call: Captured): Reply => {
      const path = call.url.slice(BASE.length).split("?")[0];
      if (path === "/login") return { json: { sessionId: "s" } };
      if (path === "/logout") return { status: 503, json: { error: "draining" } };
      throw new Error(`unexpected ${path}`);
    });
    const client = open(mf);
    await client.login("a", "b");
    await expect(client.logout()).rejects.toThrow();
    expect(client.session()).toBeNull();
  });

  it("exposes the server base URL (for configuring the offline engine worker)", () => {
    const client = open(mockFetch({ json: {} }));
    expect(client.baseUrl()).toBe(BASE);
  });

  it("adopts an externally-restored session without a login round-trip", () => {
    const client = open(mockFetch({ json: {} }));
    client.useSession("restored-1");
    expect(client.session()).toBe("restored-1");
  });

  it("reports readiness, folding a 503 into {ready:false}", async () => {
    const ready = open(mockFetch({ json: { ready: true, version: "1.2.3" } }));
    expect(await ready.readyz()).toEqual({ ready: true, version: "1.2.3" });

    const draining = open(mockFetch({ status: 503, json: { error: "draining" } }));
    expect(await draining.readyz()).toEqual({ ready: false });
  });

  it("exposes the gateways and the realtime channel", () => {
    const client = open(mockFetch({ json: {} }));
    expect(client.projects).toBeDefined();
    expect(client.acl).toBeDefined();
    expect(client.history).toBeDefined();
    expect(client.realtime).toBeDefined();
  });
});
