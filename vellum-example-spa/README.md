# Vellum · Rubric example SPA

A small **Rubric-driven single-page app** on the Vellum browser client (ADR 0015 phase 4) — the reference SPA a third
party can copy. It's built with Vite + React over [`@vellum/client`](../vellum-client-web) and
[`@vellum/react`](../vellum-react-web), and demonstrates the online + realtime surface end to end:

- **Connect** to a Vellum server and log in.
- **Browse** the server project catalog (`useProjects`) and the **local "opened" catalog** — the projects opened on
  this device (`WorkspaceSdk.list`, via `WorkspaceRegistry` persisted through the browser store), each row
  re-selectable or forgettable (`WorkspaceSdk.forget`).
- **Open** a Rubric-model project to see its recorded **Rubric schema** (metamodel) + content-type, its **structure**
  (the element graph, `WorkspaceSdk.dir` via `WorkspaceDirectory`), its **version history**, and its live
  **collaborators** ("also here", via `usePresence`).
- **Auto-update**: a remote commit's version event re-fetches the view (`useVersionEvents`).
- **Offline reads**: a network-first **service-worker read cache** (`registerReadCache` → `public/sw.js`) keeps the
  catalog/history/metadata views alive across a network blip, cleared on logout (`clearReadCache`).

The view is read-only: **editing** a Rubric model runs in the offline engine (the J2CL-transpiled client in a Web
Worker; ADR 0015 phase 2, engine-gated). This app shows everything the online client can do today, and is the shape the
engine's edit/commit/update verbs slot into.

## Run

```bash
npm install     # symlinks ../vellum-client-web and ../vellum-react-web (build them first)
npm run dev     # Vite dev server
```

Point the login screen at a Vellum server that has the phase-0 browser-readiness wiring enabled (CORS allowlist +
stream tickets — see the [Web SDK reference](../docs/vellum-web-sdk-reference.md)).

## Develop

```bash
npm run typecheck   # tsc --noEmit (strict)
npm test            # vitest (jsdom) + @testing-library/react
npm run build       # vite build → dist/
```

The tests render the components against the real client with a scripted `fetch` — no live server or browser needed —
covering the initial login screen, a successful login handing the client up, a surfaced login error, the catalog list +
selection, the local "opened" catalog (`WorkspaceSdk.list`) rows + forget, and a project detail rendering its `dir`
structure tree while registering itself in the local catalog. `npm run build` bundles the whole app (including
`@vellum/client`), which is the "it compiles and links" check.

## Layout

```
public/
  sw.js                 # network-first read-cache service worker (mirrors @vellum/client's installReadCache)
src/
  main.tsx              # mounts <App>; registers the read-cache service worker
  App.tsx               # login gate → provider → sidebar (server + local catalogs) + detail
  components/
    LoginForm.tsx       # server URL + credentials → a logged-in VellumClient
    ProjectList.tsx     # the server catalog (useProjects)
    LocalCatalog.tsx    # the local "opened" catalog (WorkspaceSdk.list via WorkspaceRegistry) + forget
    ProjectDetail.tsx   # Rubric schema + dir structure + history + presence + auto-update
  styles.css
```
