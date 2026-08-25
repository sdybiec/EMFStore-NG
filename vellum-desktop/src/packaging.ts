import { dirname, join } from "node:path";
import type { Credentials, SidecarConfig } from "./sidecar.js";
import type { DesktopAppConfig } from "./app.js";

/**
 * Native-packaging support for the web-tech desktop host (ADR 0015 phase 5): resolve the JRE, server dist, and built SPA
 * that an installer bundles alongside the app, and assemble the {@link DesktopAppConfig} the runner drives. The desktop
 * ships the *real* Java server as a loopback sidecar (Option D, zero engine port), so a packaged app carries three
 * payloads under its resources directory — a JRE, the `vellum-server` dist, and the production SPA — laid out by
 * {@link ResourceLayout}. This module is the seam between "what the installer staged on disk" and "how the main process
 * launches it", kept pure (an injected `exists` probe, no ambient I/O) so it is unit-tested without a real bundle.
 */

/** The server's launch main class — `bin/vellum-server` runs this against `lib/*`. */
export const SERVER_MAIN_CLASS = "com.humanfactor.emf.repository.launch.ServerLauncher";

/** The subdirectory names, under the app's resources root, that the installer stages each payload into. */
export interface ResourceLayout {
  /** The bundled JRE (a `jlink`/Adoptium runtime with `bin/java`). */
  readonly jre: string;
  /** The `vellum-server` dist (its `lib/*.jar` classpath). */
  readonly server: string;
  /** The production SPA build (its `index.html` entry). */
  readonly ui: string;
}

/** The default resource layout: `resources/{jre,server,ui}`. */
export const DEFAULT_LAYOUT: ResourceLayout = { jre: "jre", server: "server", ui: "ui" };

/** The resolved absolute locations of the bundled payloads. */
export interface BundledResources {
  /** The bundled JRE's `java` executable. */
  readonly javaBin: string;
  /** The server dist's `lib` directory (its `*` becomes the JVM classpath wildcard). */
  readonly serverLib: string;
  /** The SPA's `index.html`. */
  readonly uiIndex: string;
}

/** Raised when a required bundled resource is missing — a mis-staged or corrupt installer. */
export class PackagingError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "PackagingError";
  }
}

export interface ResolveResourcesOptions {
  /** The app's resources root — Electron's `process.resourcesPath` in production, or a dev staging dir. */
  readonly resourcesPath: string;
  /** The host platform (`process.platform`); selects `java` vs `java.exe`. */
  readonly platform: string;
  /** Existence probe (`fs.existsSync`); injected so resolution is testable without a real bundle. */
  readonly exists: (path: string) => boolean;
  /** Override the default `resources/{jre,server,ui}` layout. */
  readonly layout?: ResourceLayout;
}

/**
 * Resolves the bundled JRE / server / SPA under `resourcesPath`, verifying each required file is present. Throws a
 * {@link PackagingError} naming every missing piece, so a broken installer fails loudly at startup rather than spawning
 * a server that cannot start.
 */
export function resolveBundledResources(options: ResolveResourcesOptions): BundledResources {
  const layout = options.layout ?? DEFAULT_LAYOUT;
  const javaBin = join(options.resourcesPath, layout.jre, "bin", options.platform === "win32" ? "java.exe" : "java");
  const serverLib = join(options.resourcesPath, layout.server, "lib");
  const uiIndex = join(options.resourcesPath, layout.ui, "index.html");

  const missing: string[] = [];
  if (!options.exists(javaBin)) missing.push(`bundled JRE (${javaBin})`);
  if (!options.exists(serverLib)) missing.push(`server dist lib (${serverLib})`);
  if (!options.exists(uiIndex)) missing.push(`SPA entry (${uiIndex})`);
  if (missing.length > 0) {
    throw new PackagingError(`packaged resources incomplete — missing: ${missing.join("; ")}`);
  }
  return { javaBin, serverLib, uiIndex };
}

export interface DesktopConfigOptions {
  /** The dev credential the local node accepts (single-user desktop — generate one per launch via {@link devCredentials}). */
  readonly credentials: Credentials;
  /** Extra JVM flags (e.g. `-Xmx512m`), prepended before the classpath. */
  readonly jvmArgs?: readonly string[];
  /** Extra `VELLUM_*` env for the sidecar. */
  readonly env?: Readonly<Record<string, string>>;
  /**
   * The shell main process's PID (`process.pid`), threaded to the sidecar as `VELLUM_PARENT_PID` so the bundled Java
   * node self-terminates if the desktop app dies without a clean shutdown — no orphaned server. The Electron main
   * supplies this; omit it and the sidecar runs without the parent-death watchdog.
   */
  readonly parentPid?: number;
}

/**
 * Assembles the {@link DesktopAppConfig} that launches the bundled server with the bundled JRE and opens the bundled
 * SPA. The classpath is the dist's `lib/*` (Java's own classpath wildcard — no shell needed, so it is safe to spawn
 * directly). The **server serves the SPA** at `/` off the same origin as the API (ADR 0015 phase 5): `VELLUM_UI_DIR`
 * points the sidecar at the built UI dir, and the config omits `uiUrl` so the shell loads the renderer from the
 * server's own origin ({@link runDesktopApp}). Same-origin means the SPA's absolute asset paths and its offline-engine
 * Web Worker's secure context (OPFS) work — neither of which a `file://` load allows — with no CORS and no cross-origin
 * handoff.
 *
 * It also opts the sidecar into the **realtime features** the SPA already consumes: `VELLUM_EVENTS_ENABLED` (the version
 * -event SSE stream, so a commit in one tab auto-updates the others) and `VELLUM_PRESENCE_ENABLED` (the "also here"
 * presence WebSocket). Presence requires the embedded-Jetty HTTP provider, which the bundled dist selects automatically
 * (its jars are on the classpath); the standalone server leaves both off by default.
 */
export function desktopConfigFromResources(
  resources: BundledResources,
  options: DesktopConfigOptions,
): DesktopAppConfig {
  const sidecar: SidecarConfig = {
    command: resources.javaBin,
    args: [...(options.jvmArgs ?? []), "-cp", join(resources.serverLib, "*"), SERVER_MAIN_CLASS],
    credentials: options.credentials,
    // Caller env first, then the desktop defaults (so these win): serve the bundled UI at "/", and turn on the realtime
    // features (auto-update + "also here" presence — presence needs the auto-selected Jetty provider).
    env: {
      ...(options.env ?? {}),
      VELLUM_UI_DIR: dirname(resources.uiIndex),
      VELLUM_EVENTS_ENABLED: "true",
      VELLUM_PRESENCE_ENABLED: "true",
    },
    // Reap the sidecar if the shell dies without a clean stop() (a hard crash) — no orphaned server on the port.
    ...(options.parentPid !== undefined ? { parentPid: options.parentPid } : {}),
  };
  return { sidecar }; // no uiUrl: the shell loads the UI from the server's own origin
}

/**
 * A generated single-user dev credential for the local node (spec §13.2 — not a secret; the node is loopback-only and
 * the credential lives for one launch). The password is minted by the injected `random` (real: a crypto source in the
 * Electron main), so tests are deterministic.
 */
export function devCredentials(random: () => string = defaultPassword): Credentials {
  return { username: "vellum", password: random() };
}

function defaultPassword(): string {
  // Overridden in the Electron main by a crypto source; this fallback is only for non-crypto hosts/tests.
  return "local-dev";
}

/** One planned copy in the resource-staging step: a source path to its destination under the resources root. */
export interface StagedCopy {
  readonly from: string;
  readonly to: string;
  readonly kind: "dir" | "file";
}

export interface StagingSources {
  /** The JRE runtime directory (e.g. a `jlink` output, or an Adoptium JRE). */
  readonly jreDir: string;
  /** The `vellum-server` dist directory (contains `lib/`). */
  readonly serverDir: string;
  /** The production SPA build directory (contains `index.html`). */
  readonly uiDir: string;
}

/**
 * Plans the resource-staging step an installer build runs before `electron-builder`: the directory copies that populate
 * `resources/{jre,server,ui}` from a JRE, the server dist, and the built SPA. Pure — returns the copy plan; the build
 * script (`scripts/stage-resources.mjs`) executes it with real `fs`, so the layout is unit-tested without touching disk.
 */
export function planResourceStaging(
  sources: StagingSources,
  resourcesRoot: string,
  layout: ResourceLayout = DEFAULT_LAYOUT,
): StagedCopy[] {
  return [
    { from: sources.jreDir, to: join(resourcesRoot, layout.jre), kind: "dir" },
    { from: sources.serverDir, to: join(resourcesRoot, layout.server), kind: "dir" },
    { from: sources.uiDir, to: join(resourcesRoot, layout.ui), kind: "dir" },
  ];
}
