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
npm test        # vitest (node) — 20 tests, all fakes; no real server or Electron needed
npm run build
```

## Packaging (toolchain-gated)

Producing the actual desktop binary — bundling the JRE + `vellum-server` dist + the built SPA into a Tauri or
Electron app via `electron-builder`/`tauri build`, code-signing, and per-OS installers — needs those toolchains and a
platform runner, and is **not** built in this repo's default CI. The lifecycle supervisor and the shell wiring above
are the parts that are verified here; the packaging step slots the built `dist/` into that shell.
