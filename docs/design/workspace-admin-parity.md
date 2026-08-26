# WorkspaceAdmin parity checklist — Java kit ↔ web kit

The companion to [ADR 0016](../adr/0016-workspace-admin-facade.md). The ADR argues for **one conceptual
`WorkspaceAdmin` surface** — inspect / reset / bound / session / config — presented by both client kits so a team
moving between the desktop (Java: `repository-client` + `repository-clientkit`) and the web (`@vellum/client`) keeps a
single mental model. This note is the **contract that pins the two surfaces together**: a capability-by-capability map
of what each kit exposes today, and the deliberate asymmetries. Unlike the ADR (a fixed decision record), this is a
design note that **stays in step with the code** — when a capability lands in one kit, flip its row and either match it
in the other or record the deferral in [Follow-ons](#follow-ons).

## Status legend

| Mark | Meaning |
| --- | --- |
| ✅ | At parity — both kits expose the capability. |
| ◐ | Partial — one kit is ahead, or the two diverge **on purpose** (a note says which). |
| ⬜ | Gap — neither kit, or one kit only, with a follow-on tracked below. |

## Inspect

| Capability | Java kit | Web kit | Status |
| --- | --- | --- | --- |
| List locally-opened projects + state | `WorkspaceView.projects()` / `ProjectState` | `WorkspaceRegistry.list()` / `WorkspaceEntry` | ✅ |
| "Has unsynced work?" + pending ops | `ProjectSpace.hasPendingOperations()` / `pendingOperations()` (via `ProjectSpaceView.hasUncommittedChanges()`) | `WorkspaceFacade.hasPending()` / `pending()` | ✅ |
| Per-workspace usage (pending bytes/ops + snapshot size) | — (only `OperationCounts` diagnostics) | `WorkspaceHost.usage()` / `WorkspaceFacade.usage()` → `WorkspaceUsage` | ◐ web ahead ([FO-1](#follow-ons)) |
| Aggregate storage report (per-project + origin estimate) | — | `workspaceUsage()` → `StorageReport`; `readCacheUsage()` | ◐ web ahead ([FO-1](#follow-ons)) |

## Reset (safety-tiered: derived is re-fetchable, local edits are not)

| Capability | Java kit | Web kit | Status |
| --- | --- | --- | --- |
| Discard uncommitted edits, keep the checkout (`revert`) | `ProjectSpace.revert()` (also clears the commit token) | `WorkspaceFacade.revert()` (also clears the commit token) | ✅ |
| Forget one project **atomically** (workspace + catalog) | `WorkspaceView.remove()` (drops handle + durable state + closes the pending log) | `WorkspaceFacade.forget()` (registry-aware — drops worker state + registry entry) | ✅ |
| Forget every project | — (iterate handles by hand) | `forgetAllWorkspaces(registry, forgetOne)` | ◐ web ahead ([FO-2](#follow-ons)) |
| Whole-store / factory reset | — (per-project `WorkspaceStore.deleteProject` only) | `WorkspaceStore.reset()` + `resetWorkspaces(registry, store, forgetOne, { clearCaches })` | ◐ web ahead ([FO-2](#follow-ons)) |
| Clear **derived** caches only (safe) | `LocalBlobCache.clear()` | `clearReadCache()` / the `resetWorkspaces` `clearCaches` hook | ✅ |

## Bound

| Capability | Java kit | Web kit | Status |
| --- | --- | --- | --- |
| Cache budget + LRU eviction | `LocalBlobCache` — byte budget (`DEFAULT_MAX_BYTES` = 64 MiB), LRU eviction on `put` | read cache — `maxEntries` cap (default 64), `trimReadCache` (access-ordered LRU) | ✅ |
| Cache footprint accounting | `LocalBlobCache.bytes()` / `size()` | `readCacheUsage().entries` | ✅ (bytes vs entries — different metric, both bounded) |
| Drop one entry / all entries | `LocalBlobCache.evict(hash)` / `clear()` | `trimReadCache` (bulk) / `clearReadCache` | ✅ |

## Session / identity

| Capability | Java kit | Web kit | Status |
| --- | --- | --- | --- |
| Login / logout | `ServerSession.login()` / `logout()` | `VellumClient.login()` / `logout()` | ✅ |
| Adopt a restored session id | via `CredentialStore` + `UserSession` | `VellumClient.useSession()` | ✅ |
| Credential / session **persistence** | `CredentialStore` (`store`/`load`/`delete` username+secret; `EncryptedFile` / `InMemory` / `Keychain`) | `SessionStore` (session id only; `Memory` / `WebStorage`; `rememberSession` / `restoreSession`) | ◐ **intentional divergence** — browser threat model persists the *token*, never the password; off by default |
| Connectivity signal | `ConnectivityMonitor` (`checkNow` / `startHeartbeat` / `reportFailure`) | `ConnectivityMonitor` (`checkNow` / `observe` / `bindNavigatorConnectivity`) | ✅ |
| Commit-token introspection / stuck-commit recovery | `ProjectSpace.commitToken()` / `clearCommitToken()` / `currentCommitToken()` | private on `WorkspaceHost`; no public peek/clear | ⬜ web gap ([FO-3](#follow-ons)) |

## Config

| Capability | Java kit | Web kit | Status |
| --- | --- | --- | --- |
| Persisted conflict policy (per-project override + workspace default) | `ConflictPolicyStore` / `ConflictPolicyManager` | `ConflictPolicyStore` | ✅ |
| General settings key/value store | `KeyValueStore` (`InMemoryKeyValueStore`) | `SettingsStore` | ✅ |
| Effective-policy change listeners | `ConflictPolicyStore.addListener(BiConsumer)` | `ConflictPolicyStore.subscribe(listener)` | ✅ |

## Realtime (already symmetric before ADR 0016)

| Capability | Java kit | Web kit | Status |
| --- | --- | --- | --- |
| Version-event subscribe / close | `SseCommitNotifier` / `AutoUpdater` / `AutoUpdateManager` | `VersionEventStream` / `AutoUpdater` | ✅ |
| Presence subscribe / close | `PresenceManager` | `PresenceSession` | ✅ |

## Follow-ons

The open items — each a tracked asymmetry, not an accident:

- **FO-0 — the unifying `WorkspaceAdmin` object.** ADR 0016 proposes a single named facade per kit. **Web: done** —
  `WorkspaceAdmin` (`src/admin/workspace-admin.ts`) composes the registry, store, a per-project `facadeFor` resolver,
  and the persisted `ConflictPolicyStore` / `SettingsStore` / `ConnectivityMonitor` into one object
  (`list` / `usage` / `hasUnsyncedWork` / `revert` / `forget` / `forgetAll` / `clearCaches` / `reset` / `signOut` +
  the exposed stores and `onConnectivityChange`), with the derived-vs-destructive safety tiering in the surface.
  **Java: still a follow-on** — the capabilities live as the individual components (`WorkspaceView`,
  `ConflictPolicyManager`, `ServerSession`, `LocalBlobCache`, …); wrapping them in a Java `WorkspaceAdmin` aggregator is
  the mirror, blocked on nothing but FO-1/FO-2 so its surface matches the web one.
- **FO-1 — Java usage accounting.** Give the Java kit a per-workspace `usage()` and an aggregate storage report to
  mirror the web `WorkspaceUsage` / `workspaceUsage()` / `StorageReport`.
- **FO-2 — Java whole-store reset / forget-all.** Add a store-wide wipe and a `forgetAll` to mirror the web
  `WorkspaceStore.reset()` / `resetWorkspaces()` / `forgetAllWorkspaces()`; the web kit is ahead here.
- **FO-3 — web commit-token introspection.** Expose a read-only `pendingCommit()` and a guarded `clearStuckCommit()`
  on the web side to mirror Java's `commitToken()` / `clearCommitToken()`, so an app can build a "recover stuck sync"
  affordance.

## Deliberate divergences (keep, do not "fix")

- **Credential persistence** (Session row). The Java `CredentialStore` persists a username + secret and can bind an OS
  keychain; the web `SessionStore` persists only a session id and defaults to no persistence — because Web Storage is
  readable by any script on the origin, so a browser must persist a revocable token, not a reusable credential. Same
  capability, different threat model; the two are *supposed* to differ.
- **Footprint metric** (Bound row). Java bounds attachment bytes and reports `bytes()`; the web read cache bounds entry
  count and reports `entries` (origin bytes come from `navigator.storage.estimate()` via `workspaceUsage`). Both are
  bounded and introspectable; the natural unit differs per kit.

## Keeping this honest

When you add or change a capability in one kit: update its row here, and either land the mirror in the other kit or add
a numbered follow-on above. A PR that widens one kit's admin surface without touching this note is the drift this note
exists to catch. The *why* for any choice belongs in [ADR 0016](../adr/0016-workspace-admin-facade.md); the *state*
belongs here.
