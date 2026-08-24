# @vellum/desktop

The **web-tech desktop host** for Vellum (ADR 0015 phase 5, Option D). It supervises a bundled Vellum server as a
**loopback sidecar** and points [`@vellum/client`](../vellum-client-web) at it — so a Tauri/Electron shell gets the
*full-fidelity* server (the real Java merge engine, ACL enforcement, realtime) with **zero engine port**. The client
talks the same JSON/HTTP contract to `http://127.0.0.1:<port>` that it talks to any remote Vellum server.

This is the TypeScript counterpart of the RCP `LocalServerController` (the kit's "spawn a local server, wait for it to
become healthy, adopt/reap it" lifecycle), moved into the desktop shell's main process.

## What's here

| Module | Role |
| --- | --- |
| `freeLoopbackPort` | Allocate a free `127.0.0.1` port for the server to bind. |
| `ProcessLauncher` / `NodeProcessLauncher` | The spawn seam (real over `child_process`; a fake in tests). |
| `httpReadyProbe` | Poll until the server answers HTTP (any status ⇒ up); injectable clock + `fetch`. |
| `LocalVellumServer` | The sidecar supervisor: allocate a port, launch, await readiness, tear down. |
| `startLocalVellum` | Headless bootstrap → a **logged-in** `VellumClient` at the loopback base URL. |
| `runDesktopApp` + `DesktopHost` | The windowed app runner over a shell-neutral host seam. |
| `electronHost` | Adapts Electron's `app`/`BrowserWindow` to `DesktopHost`. |

The core is framework-neutral and dependency-free (only `@vellum/client`). The Electron binding is a typed adapter
against a local interface, so the package builds and tests without `electron` installed — you pass the real module in
at runtime.

## Server contract

`LocalVellumServer` launches the standalone [`vellum-server`](../repository-dist) dist (its `bin/vellum-server` runs
`ServerLauncher`) and configures it through the same `VELLUM_*` environment the docs describe:

- `VELLUM_REPOSITORY_PORT` — the allocated loopback port.
- `VELLUM_USERS` — the local dev credential (`user:password`); on a single-user desktop this is generated, not a secret.
- `VELLUM_ALLOWED_ORIGINS` — set only when the UI is served from an `http://` dev origin; a bundled `file://` UI needs none.

Readiness is "the port answers HTTP", not "a request succeeded" — a `401`/`404` still proves the server bound its
socket and is routing, which is all the supervisor needs before handing the base URL to the client (the client then
does the real authenticated login).

## Headless use

```ts
import { startLocalVellum } from "@vellum/desktop";

const session = await startLocalVellum({
  command: "/Applications/Vellum.app/Contents/Resources/vellum-server/bin/vellum-server",
  credentials: { username: "desktop", password: crypto.randomUUID() },
});
// session.client is a logged-in @vellum/client at session.baseUrl — drive it exactly like the online SDK.
const projects = await session.client.projects.listProjects();
await session.dispose(); // logout + stop the sidecar
```

## Electron shell (`main.ts`)

```ts
import electron from "electron";
import { runDesktopApp, electronHost } from "@vellum/desktop";

runDesktopApp(
  {
    sidecar: {
      command: `${process.resourcesPath}/vellum-server/bin/vellum-server`,
      credentials: { username: "desktop", password: crypto.randomUUID() },
    },
    uiUrl: `file://${__dirname}/ui/index.html`, // the bundled SPA (e.g. ../vellum-example-spa built for production)
  },
  electronHost(electron),
);
```

`runDesktopApp` waits for the shell, starts the sidecar, hands its base URL to the UI as a `?vellumBase=…` query
parameter (the renderer reads it and logs in itself — the session is never passed through the URL), opens the window,
and stops the sidecar on quit.

## Develop

```bash
npm install     # symlinks ../vellum-client-web (build it first)
npm run typecheck
npm test        # vitest (node) — 29 tests, all fakes; no real server or Electron needed
npm run build
```

## Native packaging

The packaging recipe is in place **and exercised**: an Electron main entry, a resource resolver, an `electron-builder`
config, and a resource-staging script — and the Linux target has been built end to end (see *Building an installer*
below). The desktop bundles three payloads alongside the shell — a **JRE**, the **`vellum-server` dist**, and the
**production SPA** — laid out under the app's resources dir as `resources/{jre,server,ui}`.

- **`src/packaging.ts`** — the runtime seam (pure, unit-tested). `resolveBundledResources()` finds the bundled
  `jre/bin/java`, `server/lib`, and `ui/index.html` under `process.resourcesPath` (failing loudly if any is missing);
  `desktopConfigFromResources()` assembles the `runDesktopApp` config — launching the bundled JRE against the dist's
  `lib/*` classpath wildcard (`com.humanfactor.emf.repository.launch.ServerLauncher`, no shell needed) and opening the
  SPA from a `file://` URL (so a packaged shell needs no `VELLUM_ALLOWED_ORIGINS`). `devCredentials()` mints a
  per-launch, loopback-only credential.
- **`src/electron-main.ts`** — the Electron main the installer launches: resolves the resources, builds the config, and
  drives the shell through `electronHost`. `electron` is loaded via `createRequire` so `@vellum/desktop` stays
  dependency-free and typechecks without it installed.
- **`scripts/stage-resources.mjs`** — stages a JRE + the server dist + the built SPA into `./resources/` before the
  build (mirrors the unit-tested `planResourceStaging()`).
- **`electron-builder.yml`** — per-OS targets (dmg/zip, nsis, AppImage/deb), with `extraResources` placing the staged
  payloads at `process.resourcesPath` and `extraMetadata.main` pointing Electron at `dist/electron-main.js` (the
  library `main` stays `dist/index.js`).

### Building an installer

```bash
# from repo root, after building the server dist and the SPA:
mvn -pl repository-dist -am package                    # the standalone server dist (repository-dist/target/vellum-server)
npm --prefix vellum-desktop install                    # electron + electron-builder are devDependencies
npm --prefix vellum-desktop run build

# a small, self-contained runtime instead of a full JDK: jlink the modules the server actually needs
jlink --add-modules java.se,java.compiler,jdk.httpserver,jdk.net,jdk.crypto.ec,jdk.crypto.cryptoki,jdk.unsupported,jdk.zipfs,jdk.management,jdk.naming.dns \
  --strip-debug --no-header-files --no-man-pages --compress=zip-6 --output /tmp/vellum-jre

node vellum-desktop/scripts/stage-resources.mjs /tmp/vellum-jre \
  repository-dist/target/vellum-server vellum-example-spa/dist
npm --prefix vellum-desktop run package -- --linux    # electron-builder → vellum-desktop/installers/
```

**This has been run on Linux** — `npm run package -- --linux` produces `installers/Vellum-<version>.AppImage`
(~150 MB) and `installers/Vellum-<version>.deb`, each bundling the trimmed JRE (~58 MB), the `vellum-server` dist, and
the SPA under `resources/{jre,server,ui}` — exactly where `resolveBundledResources()` looks. Verified end to end: the
staged layout resolves through the runtime seam, and the bundled JRE launches the real server from the unpacked app
(`resources/jre/bin/java -cp resources/server/lib/* ServerLauncher` → *Vellum node up*, HTTP `401` before login). The
`installers/` and `resources/` build outputs are git-ignored.

What remains is the **per-OS, signed** step: running the same `electron-builder` invocation on macOS (dmg/zip, with a
Developer-ID identity + notarization) and Windows (nsis, with an Authenticode cert). Those need the respective native
toolchains, runners, and signing certs — the Linux artifacts here are unsigned. The code and config are what all three
consume; only the signing identities and per-OS runners differ.
