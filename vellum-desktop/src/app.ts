import { LocalVellumServer } from "./sidecar.js";
import type { SidecarConfig } from "./sidecar.js";
import { handoffUrl } from "./host.js";
import type { DesktopHost } from "./host.js";
import type { BootstrapDeps } from "./bootstrap.js";

export interface DesktopAppConfig {
  readonly sidecar: SidecarConfig;
  /**
   * The renderer entry the shell loads. Omit it (the packaged default) to load the UI from the **server's own origin** —
   * the sidecar serves the bundled SPA at `/` (via `VELLUM_UI_DIR`), so UI and API share one origin. Set it for a dev
   * server (`http://localhost:5173`), which is cross-origin to the sidecar and needs the `?vellumBase=` handoff + CORS.
   */
  readonly uiUrl?: string;
}

/** A running windowed desktop app: the sidecar it supervises, the URL it opened, and its teardown. */
export interface DesktopSession {
  readonly server: LocalVellumServer;
  readonly baseUrl: string;
  dispose(): Promise<void>;
}

/**
 * Wire a web-tech desktop app: wait for the shell, start the loopback sidecar, hand its base URL to the UI, open
 * the window, and stop the sidecar on quit. The renderer does its own login (see `handoffUrl`), so this runner
 * only needs the server *up* — no credentials flow through it.
 */
export async function runDesktopApp(
  config: DesktopAppConfig,
  host: DesktopHost,
  deps: BootstrapDeps = {},
): Promise<DesktopSession> {
  await host.whenReady();

  const server = deps.makeServer ? deps.makeServer(config.sidecar) : new LocalVellumServer(config.sidecar);
  const { baseUrl } = await server.start();

  const session: DesktopSession = {
    server,
    baseUrl,
    async dispose(): Promise<void> {
      await server.stop();
    },
  };
  host.onQuit(() => session.dispose());

  // With no explicit uiUrl the server serves the SPA, so the renderer loads from the server's own origin (`baseUrl`).
  await host.openWindow(handoffUrl(config.uiUrl ?? baseUrl, baseUrl));
  return session;
}
