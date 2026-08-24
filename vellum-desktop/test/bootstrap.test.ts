import { describe, expect, it, vi } from "vitest";
import { startLocalVellum } from "../src/bootstrap.js";
import { LocalVellumServer } from "../src/sidecar.js";
import type { SidecarConfig } from "../src/sidecar.js";
import { FakeLauncher } from "./fakes.js";

const CONFIG: SidecarConfig = {
  command: "/opt/vellum/bin/vellum-server",
  port: 47200,
  credentials: { username: "desktop", password: "s3cret" },
};

/** A fetch answering the endpoints the client touches during login/logout, recording the calls. */
function scriptedFetch(calls: Array<{ method: string; path: string }>): typeof fetch {
  return (async (input: string, init?: RequestInit) => {
    const method = init?.method ?? "GET";
    const path = new URL(input).pathname;
    calls.push({ method, path });
    const body = path === "/login" ? { sessionId: "sess-desktop" } : {};
    return new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
  }) as unknown as typeof fetch;
}

/** Build a LocalVellumServer whose process/port/probe are fakes so no real server is launched. */
function fakeServer(config: SidecarConfig): LocalVellumServer {
  return new LocalVellumServer(config, {
    freePort: async () => 47999,
    launcher: new FakeLauncher(),
    probe: async () => undefined,
  });
}

describe("startLocalVellum", () => {
  it("starts the sidecar and returns a logged-in client at the loopback base URL", async () => {
    const calls: Array<{ method: string; path: string }> = [];
    const session = await startLocalVellum(CONFIG, {
      fetch: scriptedFetch(calls),
      makeServer: fakeServer,
    });

    expect(session.baseUrl).toBe("http://127.0.0.1:47200");
    expect(session.client.session()).toBe("sess-desktop");
    expect(session.server.status()).toBe("running");
    expect(calls).toContainEqual({ method: "POST", path: "/login" });
  });

  it("dispose() logs out and stops the sidecar", async () => {
    const calls: Array<{ method: string; path: string }> = [];
    const session = await startLocalVellum(CONFIG, {
      fetch: scriptedFetch(calls),
      makeServer: fakeServer,
    });
    const stop = vi.spyOn(session.server, "stop");

    await session.dispose();

    expect(calls).toContainEqual({ method: "POST", path: "/logout" });
    expect(stop).toHaveBeenCalledTimes(1);
    expect(session.client.session()).toBeNull();
  });
});
