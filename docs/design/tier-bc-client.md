# Design note — Building Tier B/C clients

**Status:** Tier C is **built** — the framework-agnostic REST/JSON **gateway** (`gateway/RepositoryGateway`,
login + read routes), the history/diff query surface (`history/{HistoryBrowser,Diff,ChangeSummary}`), batch
**mining** (`mining/{RepositoryMiner,MiningReport}`), and the **admin console** (`AdminControlApi` →
`transport/http/AdminHttpServer` + `src/main/resources/admin-ui.html`) are all shipped. **Tier B (server-hosted
browser editing) was a v1 non-goal** (spec §1.2) that has since been **built as an extension** — this note
captures what it required and why it was originally deferred; the full build-out is in
[tier-b-buildout.md](tier-b-buildout.md). · **Scope:** the connectivity-dependent client tiers behind the gateway — the counterpart to the
Tier A note. · **Related:** spec §1.2 (non-goals), §3.2 (client tiers), §6.3 (query API), §11 (mining),
§13.1 (admin service), §16 (transport extension point). **Grounded in**
`gateway/{RepositoryGateway,GatewayRequest,GatewayResponse}.java`,
`history/{HistoryBrowser,Diff,VersionInfo,OperationStats}.java`, `mining/{RepositoryMiner,MiningReport}.java`,
`admin/AdminControlApi.java`, `transport/http/server/AdminHttpServer.java`, `docs/design/tier-a-client.md` (the contrast).

---

> **Tiers B and C trade the EMF runtime for reach.** With no model runtime on the client, they gain any
> language and the browser — and give up local change capture and offline. They are connectivity-dependent by
> construction.

## The shared gate — no client EMF, so no offline

Tier A's defining asset — an EMF runtime on the client — is exactly what B and C don't have. Without it there is
no local change capture, no pending list, and no local merge, so **there is no offline mode to build** (§3.2).
What these tiers *do* have is one enabling piece: the **framework-agnostic REST/JSON gateway** over the secured
§3 service interface (`RepositoryGateway`), the transport extension point noted in §16. A concrete HTTP server
adapts requests into `GatewayRequest` and serializes `GatewayResponse` bodies to JSON; every call still carries
a `SessionId` and passes the same auth/authorization guard as a JVM client. Everything in these tiers is a
consumer of that gateway.

```
  TIER C — read / query / admin (no model runtime · connectivity-dependent)
  [ browser console ] [ REST client — any lang ] [ mobile viewer ]
                           │
                           ▼
                    ┌────────────┐        history · diff · branches · head  (query API §6.3)
                    │  REST/JSON │ ─────▶ mining reports                     (§11)
                    │  gateway   │ ─────▶ admin control                      (AdminService §13.1)
                    └────────────┘
                           │  no offline · no local ops · no local identity
                           ▼
                 Secured service → Versioning Engine

  TIER B — server-hosted editing (built as an extension; was a v1 non-goal, §1.2)
  [ browser view ] ──▶ gateway + push ──▶ [ server-hosted EMF session ] ──▶ Versioning Engine
                                            the EMF runtime moves to the server, one session per client
```

*The dividing line is where the EMF runtime lives: on the client (A), on the server (B), or nowhere (C).*

## Tier C — read / query / admin (built)

Non-JVM clients can't track model changes locally, so Tier C is scoped to **reading, querying, mining, and
administration — never editing** (§3.2). Four consumers, one gateway:

### Web console — read-only history/diff + admin

Read-only over the query API (§6.3) and the admin service (§13.1). The history/diff data is served by
`RepositoryGateway` today (`GET /projects/{id}/{branches,history,head}`, backed by
`server.getHistory`/`getBranches`/`headOf` and `history/{HistoryBrowser,Diff}`); the admin half is the shipped
operator console (`admin-ui.html` over `AdminControlApi` — node drain, campaign jobs, tenant lifecycle, quota
reconcile, ACL administration, the durable audit trail). *The admin console is itself a Tier C client.*

### REST clients / language bindings

Any language, over the gateway's JSON. Scoped to history, diff, mining (§11), and administration — the surfaces
that don't require a local model. This is the reason the gateway is **framework-agnostic**: it takes a plain
`GatewayRequest` and returns a `GatewayResponse`, so any HTTP stack (or a non-HTTP adapter) can host it.

### Mobile / read-only viewers

Browse history, review diffs, approve — the lightest consumer. Same gateway, same read model.

**Considerations for Tier C:**

- **Session over stateless HTTP** — login returns a `SessionId` carried on every request; over a fleet the
  session store is shared (§14.7) so a viewer keeps working across nodes.
- **Read-model shaping** — responses are JSON *projections* (version rows, diff summaries, mining reports), not
  serialized EMF. `OperationStats`/`ChangeSummary` already collapse an operation history into countable,
  language-neutral numbers a browser or a Python client can render.
- **Pagination / streaming** for large history and mining scans — a browser can't hold a whole repository's
  history; the query surface should page, and large mining runs belong to the batch/campaign path, not a
  synchronous request.
- **No local identity or merge** — a Tier C client never assigns element ids or resolves conflicts; those are
  Tier A / server concerns. Keeping that out is what makes the tier simple.

## Tier B — server-hosted editing (built as an extension; was a v1 non-goal)

Tier B gives a browser *full editing* by moving the EMF runtime to the **server**: editing and change-tracking
run in a **server-hosted EMF session**, one per connected client, and the browser is a pure view (the
GLSP / EMF.cloud pattern). It needs the gateway plus a bidirectional channel so the server can push model
updates to the view.

**What it required:**

- **A stateful edit session per client on the server** — the EMF resource set, its change recorder, and the
  pending list all live server-side. That is the opposite of the stateless read gateway, and the operative cost:
  session lifecycle, sticky routing/affinity, memory pressure, and eviction of idle sessions.
- **A push channel** — the view is downstream of a model it doesn't hold, so edits and remote updates must be
  streamed to it (the same hint-then-pull or event-stream shape the admin console already uses).
- **Reuse of the Core SDK server-side** — the change tracker, ProjectSpace, and merger are the same components,
  just hosted next to the versioning engine rather than on the client.

**Why it was a v1 non-goal (§1.2):** it **forgoes offline** by construction (the model isn't on the client) and
adds stateful, memory-bound server sessions to an otherwise stateless, horizontally-scalable server — a
different operational profile. It has since been **built as an extension** (`editsession/{server/EditSession,server/EditSessionHost,server/EditViewProtocol,ViewCommand,ViewSnapshot}`,
`transport/http/{client/EditViewHttpClient,server/EditViewHttpServer}`, `edit-view.html`); the full build-out is documented in
[tier-b-buildout.md](tier-b-buildout.md).

## The chooser

| Client | Tier | Capability | Model runtime | Offline | Consumes |
|--------|------|-----------|---------------|---------|----------|
| **Web editing client** | B | full edit, browser is a view | **server-hosted EMF session** | no | gateway + push channel |
| **Web console** | C | read + admin | none (read model) | no | query API §6.3, `AdminService` §13.1 |
| **REST clients / bindings** | C | read / query / mining / admin | none | no | gateway JSON |
| **Mobile / read-only viewers** | C | review — browse, diff, approve | none | no | gateway JSON |

## Bottom line

Tier C is a **thin read/query/admin skin over the gateway** — already built, and simple precisely because it
owns no model, no identity, and no merge. Tier B is the one place the picture changes: it buys browser editing
by relocating the EMF runtime to the server and accepting stateful sessions and no offline — originally a
deliberate v1 non-goal, since **built as an extension** ([tier-b-buildout.md](tier-b-buildout.md)). The invariant across all three
tiers is the same one that opens the Tier A note: **where the EMF runtime lives decides what the client can do.**
