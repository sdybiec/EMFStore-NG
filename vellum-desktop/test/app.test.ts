import { describe, expect, it } from "vitest";
import { runDesktopApp } from "../src/app.js";
import { handoffUrl } from "../src/host.js";
import { electronHost } from "../src/electron.js";
import type { ElectronApi } from "../src/electron.js";
import { LocalVellumServer } from "../src/sidecar.js";
import type { SidecarConfig } from "../src/sidecar.js";
import { FakeLauncher, FakeHost } from "./fakes.js";

const CONFIG: SidecarConfig = {
  command: "/opt/vellum/bin/vellum-server",
  port: 47300,
  credentials: { username: "desktop", password: "s3cret" },
};

function fakeServer(config: SidecarConfig): LocalVellumServer {
  return new LocalVellumServer(config, {
    freePort: async () => 47999,
    launcher: new FakeLauncher(),
    probe: async () => undefined,
  });
}

describe("handoffUrl", () => {
  it("appends the sidecar base URL as a query parameter", () => {
    const url = handoffUrl("http://localhost:5173/", "http://127.0.0.1:47300");
    expect(new URL(url).searchParams.get("vellumBase")).toBe("http://127.0.0.1:47300");
  });

  it("works for a bundled file:// UI", () => {
    const url = handoffUrl("file:///Applications/Vellum.app/ui/index.html", "http://127.0.0.1:47300");
    const parsed = new URL(url);
    expect(parsed.protocol).toBe("file:");
    expect(parsed.searchParams.get("vellumBase")).toBe("http://127.0.0.1:47300");
  });
});

describe("runDesktopApp", () => {
  it("waits for the host, starts the sidecar, and opens the window at the handoff URL", async () => {
    const host = new FakeHost();
    const session = await runDesktopApp({ sidecar: CONFIG, uiUrl: "http://localhost:5173/" }, host, {
      makeServer: fakeServer,
    });

    expect(host.ready).toBe(true);
    expect(session.server.status()).toBe("running");
    expect(host.openedUrls).toHaveLength(1);
    expect(new URL(host.openedUrls[0]!).searchParams.get("vellumBase")).toBe("http://127.0.0.1:47300");
  });

  it("with no uiUrl, loads the UI from the server's own origin (server-serves-the-SPA, phase 5)", async () => {
    const host = new FakeHost();
    await runDesktopApp({ sidecar: CONFIG }, host, { makeServer: fakeServer });
    const opened = new URL(host.openedUrls[0]!);
    expect(opened.origin).toBe("http://127.0.0.1:47300"); // the renderer loads from the sidecar's own origin
    expect(opened.searchParams.get("vellumBase")).toBe("http://127.0.0.1:47300");
  });

  it("stops the sidecar when the host quits", async () => {
    const host = new FakeHost();
    const session = await runDesktopApp({ sidecar: CONFIG, uiUrl: "http://localhost:5173/" }, host, {
      makeServer: fakeServer,
    });

    await host.quit();
    expect(session.server.status()).toBe("stopped");
  });
});

describe("electronHost", () => {
  it("adapts Electron's app/BrowserWindow to the DesktopHost seam", async () => {
    const loaded: string[] = [];
    let beforeQuit: (() => void) | null = null;
    let windowsCreated = 0;

    const electron: ElectronApi = {
      app: {
        whenReady: async () => undefined,
        on: (_event, handler) => {
          beforeQuit = handler;
        },
        quit: () => {},
      },
      BrowserWindow: class {
        constructor(_options: unknown) {
          windowsCreated += 1;
        }
        async loadURL(url: string): Promise<void> {
          loaded.push(url);
        }
      },
    };

    const host = electronHost(electron);
    await host.whenReady();

    let quitRan = false;
    host.onQuit(() => {
      quitRan = true;
    });

    await host.openWindow("http://127.0.0.1:47300/ui");
    expect(windowsCreated).toBe(1);
    expect(loaded).toEqual(["http://127.0.0.1:47300/ui"]);

    beforeQuit!();
    expect(quitRan).toBe(true);
  });
});
