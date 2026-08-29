import { describe, expect, it } from "vitest";
import { LocalVellumServer } from "../src/sidecar.js";
import type { SidecarConfig, SidecarDeps } from "../src/sidecar.js";
import { ServerExitedError, ServerNotReadyError } from "../src/errors.js";
import { FakeLauncher } from "./fakes.js";

const CONFIG: SidecarConfig = {
  command: "/opt/vellum/bin/vellum-server",
  port: 47100,
  credentials: { username: "desktop", password: "s3cret" },
  allowedOrigins: ["http://localhost:5173"],
};

function deps(overrides: Partial<SidecarDeps> = {}): { deps: SidecarDeps; launcher: FakeLauncher } {
  const launcher = new FakeLauncher();
  return {
    launcher,
    deps: {
      freePort: async () => 47999,
      launcher,
      probe: async () => undefined, // ready immediately
      ...overrides,
    },
  };
}

/**
 * Builds a config with `key` **absent**, rather than present and set to `undefined`.
 *
 * Under `exactOptionalPropertyTypes` those are two different types, and only the first one is what "no port was
 * configured" means: an object literal carrying `port: undefined` has the key, so a `"port" in config` test or a
 * spread onto a defaulted base behaves differently from a config that simply never mentioned it. These tests said
 * the second and meant the first, and nothing noticed until they were typechecked.
 */
function without<T extends object, K extends keyof T>(config: T, key: K): Omit<T, K> {
  return Object.fromEntries(Object.entries(config).filter(([k]) => k !== key)) as Omit<T, K>;
}

describe("LocalVellumServer", () => {
  it("starts, becomes ready, and reports the loopback base URL", async () => {
    const { deps: d, launcher } = deps();
    const server = new LocalVellumServer(CONFIG, d);

    const running = await server.start();

    expect(running.port).toBe(47100);
    expect(running.baseUrl).toBe("http://127.0.0.1:47100");
    expect(server.status()).toBe("running");

    const spec = launcher.launched[0]!;
    expect(spec.command).toBe("/opt/vellum/bin/vellum-server");
    expect(spec.env.VELLUM_REPOSITORY_PORT).toBe("47100");
    expect(spec.env.VELLUM_USERS).toBe("desktop:s3cret");
    expect(spec.env.VELLUM_ALLOWED_ORIGINS).toBe("http://localhost:5173");
  });

  it("allocates a free port when none is configured", async () => {
    const { deps: d } = deps();
    const server = new LocalVellumServer(without(CONFIG, "port"), d);

    const running = await server.start();
    expect(running.port).toBe(47999);
    expect(running.baseUrl).toBe("http://127.0.0.1:47999");
  });

  it("omits VELLUM_ALLOWED_ORIGINS when no origins are configured", async () => {
    const { deps: d, launcher } = deps();
    const server = new LocalVellumServer({ ...CONFIG, allowedOrigins: [] }, d);
    await server.start();
    expect(launcher.launched[0]!.env.VELLUM_ALLOWED_ORIGINS).toBeUndefined();
  });

  it("passes VELLUM_PARENT_PID for parent-death reaping when parentPid is set, else omits it", async () => {
    const withPid = deps();
    await new LocalVellumServer({ ...CONFIG, parentPid: 4242 }, withPid.deps).start();
    expect(withPid.launcher.launched[0]!.env.VELLUM_PARENT_PID).toBe("4242");

    const noPid = deps();
    await new LocalVellumServer(without(CONFIG, "parentPid"), noPid.deps).start();
    expect(noPid.launcher.launched[0]!.env.VELLUM_PARENT_PID).toBeUndefined();
  });

  it("rejects with ServerExitedError when the process crashes before it is ready", async () => {
    const { deps: d, launcher } = deps({ probe: () => new Promise<void>(() => {}) /* never ready */ });
    const server = new LocalVellumServer(CONFIG, d);

    const started = server.start();
    // The launch happened synchronously (explicit port ⇒ no await before launch); crash the process.
    launcher.last!.exit(1);

    await expect(started).rejects.toBeInstanceOf(ServerExitedError);
    await expect(started).rejects.toMatchObject({ code: 1 });
    expect(server.status()).toBe("failed");
  });

  it("rejects and kills the process when readiness times out", async () => {
    const { deps: d, launcher } = deps({
      probe: async () => {
        throw new ServerNotReadyError("timed out");
      },
    });
    const server = new LocalVellumServer(CONFIG, d);

    await expect(server.start()).rejects.toBeInstanceOf(ServerNotReadyError);
    expect(server.status()).toBe("failed");
    expect(launcher.last!.killed).toBe(true);
  });

  it("stop() kills the running process and resolves", async () => {
    const { deps: d, launcher } = deps();
    const server = new LocalVellumServer(CONFIG, d);
    await server.start();

    await server.stop();
    expect(launcher.last!.killed).toBe(true);
    expect(server.status()).toBe("stopped");
  });

  it("stop() is a no-op when never started", async () => {
    const { deps: d } = deps();
    const server = new LocalVellumServer(CONFIG, d);
    await server.stop();
    expect(server.status()).toBe("stopped");
  });

  it("refuses a second start()", async () => {
    const { deps: d } = deps();
    const server = new LocalVellumServer(CONFIG, d);
    await server.start();
    await expect(server.start()).rejects.toThrow(/idle/);
  });
});
