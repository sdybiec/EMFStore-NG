# Vellum Web SDK — reference

The browser client tier for Vellum (ADR 0015), mirroring the headless Java
[`WorkspaceSdk`](../repository-client/src/main/java/com/humanfactor/emf/repository/client/workspace/WorkspaceSdk.java)
so the mental model transfers between the two. Two packages:

- **`@vellum/client`** ([`vellum-client-web`](../vellum-client-web)) — the framework-neutral core: transport, the
  gateway contracts, the sync endpoint, realtime consumption, the browser storage seams, and (gated on the J2CL
  transpile) the offline engine runtime.
- **`@vellum/react`** ([`vellum-react-web`](../vellum-react-web)) — thin React hooks over the core.

A runnable **example SPA** ([`vellum-example-spa`](../vellum-example-spa)) wires both packages together — login →
catalog → a Rubric project's schema/history/presence with auto-update — as the copy-me starting point for a new app.

For a **web-tech desktop** app (ADR 0015 phase 5, Option D), [`@vellum/desktop`](../vellum-desktop) runs the real
Vellum server as a loopback sidecar and points `@vellum/client` at it — full server fidelity with zero engine port.

## Mental model

`WorkspaceSdk`'s lifecycle is **open → addServer → login → share/checkout → use → edit → commit/update/sync/resolve →
close**. The browser mirrors it with one simplification: a `VellumClient` targets **one** server (its base URL), so
`open` and `addServer` collapse into `VellumClient.open(baseUrl)`.

```
VellumClient.open(baseUrl)          // open + addServer
  → login(user, pass)               // authenticate; session carried on every call
  → projects / acl / history        // read the catalog, ACLs, version graph (online now)
  → endpoint                        // the sync transport: commit / head / changes / lock
  → realtime + VersionEventStream   // react to remote commits (auto-update) …
  + PresenceSession                 // … and to who else is here
  → [offline engine]                // share/checkout/use/edit/commit/update/sync/resolve — in a Web Worker
  → logout()                        // close
```

## Status legend

| Mark | Meaning |
| --- | --- |
| **✅ now** | Implemented and tested in `@vellum/client` today (online baseline + realtime). |
| **⚙️ engine** | Provided by the offline engine (`vellum-engine-web`, the J2CL transpile of the Java client), driven from a Web Worker. The seams and runtime are built/scaffolded; the transpile itself is the remaining step (ADR 0015 phase 2.6). |
| **🚫 n/a** | Desktop-only (local filesystem); not applicable to a browser, or replaced by a browser idiom. |

## `WorkspaceSdk` → browser mapping

| `WorkspaceSdk` (Java) | Browser equivalent | Status |
| --- | --- | --- |
| `open(Path root[, ConnectionProvider])` | `VellumClient.open(baseUrl, options?)` — no local root; the browser workspace is IndexedDB/OPFS | ✅ now |
| `addServer(id, host, port, protocol, repo)` | folded into `open(baseUrl)` (one server per client) | ✅ now |
| `login(serverId, user, pass, remember)` | `client.login(user, pass)` → session id | ✅ now |
| `logout(serverId)` | `client.logout()` | ✅ now |
| `servers()` | — (one server per client) | 🚫 n/a |
| `list()` | local checked-out handles — engine workspace registry | ⚙️ engine |
| `share(serverId, projectId, localName, initial)` | `engine.share(...)` (worker RPC) | ⚙️ engine |
| `checkout(serverId, projectId, localName)` | `engine.checkout(...)` | ⚙️ engine |
| `checkoutVersion(localName, version)` | `engine.checkoutVersion(...)` | ⚙️ engine |
| `project(localName)` / `use(localName)` | `engine.use(...)` (opens the local `ProjectSpace`) | ⚙️ engine |
| `edit(localName)` → `ApiChangeRecorder` | `engine.edit(...)` (records operations into the pending log) | ⚙️ engine |
| `commit(localName, message)` | `engine.commit(...)` → drives `endpoint.commit` under the hood | ⚙️ engine |
| `update(localName, policy)` | `engine.update(...)` (fetch changes + merge) | ⚙️ engine |
| `sync(localName, message[, policy])` | `engine.sync(...)` (update then commit) | ⚙️ engine |
| `resolve(localName, policy)` | `engine.resolve(...)` | ⚙️ engine |
| `conflicts(localName)` → `ConflictInbox` | `engine.conflicts(...)` | ⚙️ engine |
| `previewUpdate(localName, policy)` → `MergePreview` | `engine.previewUpdate(...)` | ⚙️ engine |
| `dir(localName)` → `DirectoryFacade` | `engine.dir(...)` | ⚙️ engine |
| `forget(localName, purge)` | `engine.forget(...)` (drops the workspace handle + local state) | ⚙️ engine |
| `export(Path)` / `importBundle(Path, …)` | browser download/upload of a bundle (future) | 🚫 n/a |
| `close()` | `client.logout()` + close streams + worker teardown | ✅ now |
| — (browser addition) | `client.readyz()` — server readiness | ✅ now |
| — (browser addition) | version-event + presence consumption | ✅ now |

---

## `VellumClient` — open, auth, readiness (✅ now)

```ts
import { VellumClient } from "@vellum/client";

const client = VellumClient.open("https://vellum.example", options?);
```

| Member | Signature | Notes |
| --- | --- | --- |
| `VellumClient.open` | `(baseUrl: string, options?: VellumClientOptions) => VellumClient` | `options`: `fetch`, `correlationId`, `eventSourceFactory`, `webSocketFactory` (all injectable for tests/non-browser hosts). |
| `login` | `(username: string, password: string) => Promise<string>` | Stores the session; resolves the session id. |
| `logout` | `() => Promise<void>` | Best-effort; clears the local session even if the network call fails. |
| `useSession` | `(sessionId: string \| null) => void` | Adopt a session restored from a prior page load. |
| `session` | `() => string \| null` | The current session id. |
| `readyz` | `() => Promise<Readiness>` | `GET /readyz`; a 503 resolves to `{ ready: false }`. |
| `transport` | `VellumTransport` | The HTTP transport (session + correlation headers, typed errors). |
| `projects` / `acl` / `history` | gateways | See below. |
| `endpoint` | `RepositoryEndpoint` | The sync transport. |
| `realtime` | `Realtime` | The SSE/WebSocket openers. |

## `client.projects` — catalog & metadata (✅ now)

The `RepositoryGateway` contract, over HTTP.

| Method | Signature |
| --- | --- |
| `listProjects` | `() => Promise<string[]>` |
| `headOf` | `(projectId: string, branch?: string) => Promise<string>` |
| `branches` | `(projectId: string) => Promise<string[]>` |
| `contentTypeOf` | `(projectId: string) => Promise<string \| null>` |
| `metamodelOf` | `(projectId: string) => Promise<string \| null>` |
| `details` | `(projectId: string) => Promise<ProjectDetails>` — head + branches + contentType + metamodel, fetched concurrently |
| `deleteProject` | `(projectId: string, confirmation: string) => Promise<void>` — typed confirmation guards a mis-click |

## `client.acl` — role grants (✅ now)

The `AclGateway` contract; requires ADMIN on the project. The server enforces the last-admin invariant.

| Method | Signature |
| --- | --- |
| `grants` | `(projectId: string) => Promise<Grants>` (`Record<user, "READER" \| "WRITER" \| "ADMIN">`) |
| `grant` | `(projectId: string, username: string, role: RemoteRole) => Promise<void>` |
| `revoke` | `(projectId: string, username: string) => Promise<void>` |

## `client.history` — version graph (✅ now)

| Method | Signature |
| --- | --- |
| `history` | `(projectId: string, branch?: string) => Promise<VersionSummary[]>` — newest-first; `{ id, branch, author?, message?, operations, hasSnapshot, previous?, mergedFrom?, tags }` |

## `client.endpoint` — sync transport (✅ now)

The `RepositoryEndpoint` seam — the five operations the sync loop drives. The offline engine composes higher-level
verbs (`commit`/`update`/`sync`) on top of these.

| Method | Signature |
| --- | --- |
| `commit` | `(projectId, branch, expectedBase, changePackage, log, options?) => Promise<CommitReceipt>` — `options.idempotencyKey` de-dupes a retried commit; the operation payloads are opaque `WireCodec` values |
| `headOf` | `(projectId, branch) => Promise<string>` |
| `getChanges` | `(projectId, from, to) => Promise<WireOperations>` |
| `acquireLock` | `(projectId) => Promise<WireLockToken>` |
| `releaseLock` | `(projectId, token) => Promise<void>` |

## `client.realtime` + consumers — auto-update & presence (✅ now)

The transports mint a short-lived, single-use stream ticket (a browser `EventSource`/`WebSocket` can't set the session
header), then connect with `?ticket=`.

```ts
import { VersionEventStream, PresenceSession } from "@vellum/client";

const events = VersionEventStream.open(client.realtime, projectId, {
  onEvent: (e) => engine.update(e.projectId, e.branch), // e = { projectId, branch, version }
});
const presence = PresenceSession.open(client.realtime, projectId, {
  onPeers: (peers) => render(peers), // peers = [{ user, node, since }]
});
presence.announce("structure-node-id");
```

Both reconnect with capped exponential backoff, minting a **fresh ticket** each time (native auto-reconnect can't reuse
a single-use ticket). `client.realtime` also exposes the lower-level `mintTicket`, `openVersionEvents`, `openPresence`.

## Offline engine surface (⚙️ engine)

The `WorkspaceSdk` verbs that touch a local workspace — `share`, `checkout`, `use`, `edit`, `commit`, `update`, `sync`,
`resolve`, `conflicts`, `previewUpdate`, `forget` — are provided by the **offline engine**: the J2CL transpile of the
Java client tier (`vellum-engine-web`), running in a **Web Worker** and driven from the main thread over a Promise-RPC
proxy:

```ts
// The shape once the transpile lands (ADR 0015 phase 2.6/2.7); the runtime + seams are built today.
import { WorkspaceClient } from "@vellum/client";
const workspace = new WorkspaceClient(endpointFromWorker(new Worker("./vellum-worker.js")));
await workspace.login("alice", "pw");
await workspace.call("checkout", "my-project", "my-project");
await workspace.commit("my-project", "main", head);
```

The engine runs the *same* server-validated merge/protocol code the desktop runs (parity guaranteed by construction and
gated by the merge-algebra fixture suite). It persists through the browser seams: `OpfsPendingLogStore` (the durable
pending-op log), `IndexedDbWorkspaceStore` (registry + snapshots), and `RepositoryEndpoint` (fetch). Web Locks enforce
one writer per workspace across tabs.

## `@vellum/react` — hooks (✅ now)

```tsx
import { VellumProvider, useProjects, useVersionEvents, usePresence } from "@vellum/react";
```

| Hook | Returns |
| --- | --- |
| `useVellumClient()` | the `VellumClient` from the nearest `<VellumProvider>` |
| `useProjects()` | `{ projects, loading, error, reload }` |
| `useVersionEvents(projectId, onEvent?)` | `{ event, status }` — the auto-update trigger |
| `usePresence(projectId)` | `{ peers, announce, status }` — the "also here" list |

## Errors

Every rejection is a typed `VellumError` subclass, so callers branch on the failure kind:

| Status | Error | Meaning |
| --- | --- | --- |
| 401 | `AuthError` | no/invalid/expired session — re-`login` |
| 403 | `ForbiddenError` | session valid, permission missing |
| 404 | `NotFoundError` | project/version does not exist |
| 409 | `ConflictError` | optimistic conflict (stale base) — update and retry |
| 402 | `QuotaError` | quota exhausted (`.scope`) |
| 429/503 | `UnavailableError` | rate-limited / draining (`.retryAfterSeconds`) |
| 422 | `ValidationError` | commit rejected: the model failed validation |
| 423 | `LockUnavailableError` | the project's `sync` lock is held |
| 413 | `PayloadTooLargeError` | request body over the server limit |
| 0 | `NetworkError` | no HTTP response — offline, TLS, or a CORS block |

## Server requirements

The server must have the phase-0 browser-readiness wiring enabled: CORS with the SPA's origin on the allowlist
(`vellum.allowed.origins`, credential-free), and stream tickets (`POST /stream-tickets`) with ticket-authenticated
SSE/presence endpoints. See [ADR 0015](adr/0015-vellum-in-the-browser-offline-first-spas.md) phase 0.

## See also

- [ADR 0015](adr/0015-vellum-in-the-browser-offline-first-spas.md) — the decision, phased plan, and current progress.
- [`vellum-client-web/README.md`](../vellum-client-web/README.md) — the core package, per-area detail.
- [`vellum-react-web/README.md`](../vellum-react-web/README.md) — the React bindings.
- [`WorkspaceSdk.java`](../repository-client/src/main/java/com/humanfactor/emf/repository/client/workspace/WorkspaceSdk.java)
  — the Java façade this mirrors.
