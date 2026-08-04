<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/branding/vellum-wordmark-dark.svg">
  <img alt="Vellum — Every change, written to last." src="docs/branding/vellum-wordmark-light.svg" width="440">
</picture>

# Vellum

> *Every change, written to last.*

**Vellum** is an operation-based, offline-capable **version control repository for EMF
models**. Instead of versioning the serialized files of a model, Vellum records the
*operations* that change it — so conflict detection, merging, history and diffing all
happen on the model level, never the text level. Clients edit in parallel (even
offline) and synchronize with a server that keeps the full, fine-grained history.

Vellum understands your models, so an invalid serialization or a dangling link after a
merge simply cannot happen.

## Start here

| You want to… | Read |
|---|---|
| Understand the design end to end | [**Specification**](docs/EMFStore-NG-Specification.md) |
| See the diagrams | [`docs/diagrams/`](docs/diagrams/README.md) |
| Track what's built | [Implementation Status](IMPLEMENTATION.md) |

Core capabilities: operation-based change tracking · commit / update / sync with
optimistic concurrency · fine-grained conflict detection and interactive merging ·
branching history with differencing · pluggable authentication & authorization ·
offline work · model upgrade across metamodel versions (via **Cambium**) · large-model
partitioning (via **Tessera**).

## Build

Maven, **Java 17+**:

```bash
mvn test        # compile + run the test suite
mvn package     # build the jar
```

| | |
|---|---|
| Group ID | `com.humanfactor.emf` |
| Artifact ID | `repository` |
| Base package | `com.humanfactor.emf.repository` |

> **Vellum** is the product name; underneath, the library carries the neutral
> `com.humanfactor.emf.repository` identity (artifact `repository`) — a descriptive name
> in the same `com.humanfactor.emf.*` family as **Cambium** (model evolution,
> `…emf.emodel`) and **Tessera** (model partitioning, `…emf.partitioning`), both of which
> Vellum integrates. Brand on top, library underneath.

## Status

All **11 phases** of the plan (spec §17) are implemented and tested — **449 tests,
all green** — across **27 packages**, plus the full EMF integration layer, a JSON/HTTPS
client↔server transport (with idempotent commit, streaming, and a Prometheus `/metrics`
endpoint) plus a Hessian binary binding behind the same seam, shared JDBC stores for horizontal scale, and a real production binding behind every
pluggable SPI (LDAP authn, JDBC persistence, EMF Validation, and the Cambium/Tessera
adapters). See
[IMPLEMENTATION.md](IMPLEMENTATION.md) for the phase-by-phase status and the
custom-strategy SPI reference.

## Modules

The library is `com.humanfactor.emf.repository`; each package below is a sub-package of it.
The operation core is metamodel-agnostic (spec §4.1) — the EMF integration layer is the only
part that touches Eclipse EMF, and its dependency is `provided`.

**Core model & operations**
- `model` — the attributed-graph model: `ModelElementId`, `ModelElement`, `Project`
- `operation` — the §4.2 operation taxonomy with the `apply`/`reverse`/`canonize` algebra
- `change` — `ChangePackage`, `LogMessage`
- `version` — the version tree: `VersionId`, `Version`, `Branch`, `Snapshot`

**Client**
- `client` — `ChangeRecorder` SPI (+ default), `ProjectSpace`, durable pending log, sync controller
- `conflict` — conflict-detection strategies (fine-grained), detector, requires-closure
- `merge` — two-phase merge + headless merge policies (prefer-local / prefer-incoming / abort) and an interactive per-decision policy

**Server**
- `server` — `VersioningEngine`, `RepositoryService`, `SecuredRepositoryService`, `PersistenceProvider` (in-memory + JDBC), `LockManager`, `CommitQuota` (identity-, tenant-, project-, branch-, role-, time-window, per-operation-type, **and** per-metamodel-type commit budgets over `TenantResolver`/`RoleResolver`/`OperationClassifier`: in-memory + shared JDBC)
- `security` — pluggable authentication (in-memory, LDAP) + sessions, ACL authorization, roles/actions
- `history` — history / diff view-model
- `integrity` — model-integrity constraints + soft conflicts
- `mining` — repository-mining API
- `admin` — audited admin service (with audit-log shipping to a JSON-lines sink), retention/quota, maintenance mode, metrics
- `migration` — metamodel-migration strategy + re-baseline service

**Robustness & scale (§14)**
- `validation` — commit trust-boundary validation
- `protocol` — format negotiation, idempotent commit tokens, rate limiting
- `blob` — content-addressed large-value store (in-memory default + `FilesystemBlobStore`, a streaming, disk-backed production backend)
- `crypto` — per-tenant encryption at rest: authenticated AES-GCM `PayloadCipher` behind a `TenantKeyring` (KMS seam), layered over the byte-backed persistence provider through an `EncryptingVersionCodec`, with online **key rotation** (generation-stamped blobs open under retained keys; a re-encryption pass lets the old key be retired) and **key escrow & recovery** (each data key wrapped under an escrow public key into an `EscrowVault`, so a custodian holding the escrow private key can rebuild a lost keyring), and an **HSM** boundary (an `HsmTenantKeyring` over an `HsmDevice` whose keys never leave the device — the seal/open runs inside it, addressed only by handle), and a **key-usage audit log** (an `AuditingTenantKeyring` records every seal/open — and every refused open — to a `KeyUsageLog` that can ship into the server's NDJSON SIEM pipeline), and **key-compromise revocation** (a compromised generation is blocked fail-closed — refused on open even while its key is still present — behind the rotate → re-encrypt → revoke runbook), and **crypto agility** (each generation is bound to a `CipherSuite`, so migrating from AES-GCM to ChaCha20-Poly1305 — or a **post-quantum** suite — is just rotating to a generation under the new algorithm; the `PostQuantumCipherSuite` is a hybrid AEAD cascade — AES-GCM ∘ ChaCha20-Poly1305 under two derived keys — so an adversary must break both, the "harvest now, decrypt later" defence, with a lattice KEM/AEAD dropping into a leg behind the same seam)
- `event` — update-notification transport
- `observability` — Prometheus-format metrics exporter + request counters (scraped at `/metrics`)
- `partition` — large-model partitioning strategies

**Frontends & transport**
- `cli` — headless CLI over the Core SDK
- `gateway` — framework-agnostic REST/JSON seam (read/query routes)
- `transport` — client↔server transport behind the `RepositoryEndpoint` seam. A JDK-only JSON/HTTPS binding (`RepositoryHttpServer` with tunable connection backlog / worker-pool executor / graceful-drain shutdown / request-response time limits, and `RepositoryHttpClient` with connect and per-request timeouts) over a dependency-free JSON wire codec; **plus a Hessian binary binding** (`HessianRepositoryServer` + `RemoteRepositoryService`) over the same `WireCodec`, guarded by a whitelist-mode deserialization type-allowlist (`HessianTypeAllowlist`; Hessian is a `provided`, opt-in dependency), plus a prototype **RPC** variant (`HessianRpcServer`/`HessianRpcClient` over `HessianSkeleton`/`HessianProxyFactory`) that marshals the raw domain graph directly via `HessianDomainSerializerFactory` (custom record / `Instant` / immutable-collection serializers), and a **hybrid** (`HybridRepositoryServer`/`HybridRepositoryClient`) that routes small chatty calls through Hessian RPC and bulk transfers through length-framed streaming — one port, threshold-based, and **both wires over one TLS `SSLContext`** (the RPC path rides a `java.net.http.HttpClient` via `JavaNetHessianConnectionFactory`, so RPC and streaming share the same handshake). The RPC endpoint also deploys into a real **Jetty 12 (`jakarta.servlet`) container** two ways: `JettyHessianServer` + `VellumHessianServlet` wraps the servlet-agnostic `HessianSkeleton` (no jar rewriting), and `TransformedHessianServer` mounts **Caucho's own `HessianServlet`** after the **Eclipse Transformer** ports it `javax`→`jakarta` — loaded through a surgical child-first classloader that takes only the five servlet-touching classes the transformer actually rewrites from the ported jar and shares the application's single Hessian `io` copy. Both deployments are CI-verified (plaintext and TLS) to carry the full raw-domain taxonomy. The Jetty deployment also mounts a **streaming-checkout** servlet (`SnapshotStreamServlet`, read by `SnapshotStreamClient`) beside the RPC one: a fresh client bootstraps the whole project snapshot as NDJSON — element-by-element, never one buffered body — over the `SnapshotSource` seam, then syncs over RPC against the same host, so it needs nothing on disk to start. Both the in-process service and the remote clients implement `RepositoryEndpoint`, so the sync controller (commit / update / locked sync, with idempotent commit) runs **unchanged over the network** on any of these wires

**EMF integration layer** (EMF as a `provided` dependency)
- `emf` — EMF `Resource` ⇄ `Project` mapper (file-based `.ecore`/`.xmi` loaders; enum ↔ literal-name conversion at the boundary; **feature-map groups** mapped through their derived containment subsets and **external cross-metamodel types** resolved by name via `EmfTypes`, so a model with a `books` `EFeatureMapEntry` group and external `Person` patrons round-trips whole), notification + command-stack recorders (with suspend/resume so applied remote updates don't echo back as local edits), write-through EMF-backed project, EMF Validation constraint. A worked `client` tutorial on the real Gutenberg library model runs on top: fresh EMF clients **stream the whole library over the wire** (`SnapshotStreamClient`, nothing on disk but the schema), share it over the **Jetty Hessian RPC** server with **near-real-time** polling synchronization (`RealtimeSynchronizer`), and an editing client drives its local model through `emf.edit` `EditingDomain`/`SetCommand`/`CommandStack` with **do / undo / redo** — every command, undo, and redo just another operation on the wire — its peer converging in real time; and **conflict detection & resolution** — fine-grained per-feature detection lets parallel edits coexist, while a genuine collision is resolved by a headless merge policy (keep-local or take-incoming) or an **interactive** policy that asks the user to resolve each conflict on its own (keep one, take the other); and **branching with merge across branches** — a `feature` branch forks beside `trunk`, the two diverge, and the branch's work is merged back into trunk (non-overlapping edits integrate untouched, collisions resolved by policy, the feature branch itself untouched); and **version history & diff** — a `HistoryBrowser` shows the change log (author, time, message, change summary per commit) and the operation-level diff between any two versions, which — because Vellum versions operations — *is* the exact edit that happened; and **offline editing with reconnect** — a roaming client edits while disconnected (pending operations mirrored to a crash-recoverable durable log), survives a process crash, then recovers its offline work from disk and syncs (update + commit) against a server a colleague has since advanced; **EMF validation & integrity** — EMF Validation surfaces a metamodel constraint violation (a book missing its required author) as an integrity warning, and the server's trust-boundary validator rejects a structurally malformed commit before it touches the repository; **security & authorization** — the library is served through a `SecuredRepositoryService` where every call carries an authenticated session and a per-project role ACL (`ADMIN ⊇ WRITER ⊇ READER`): a bad password gets no session, a reader can check out but not commit, and a user with no role is refused entirely; **model evolution via Cambium** — the metamodel evolves v2.2.0 → v2.3.0 (a book's `title` renamed to `name`) and the instance migrates through a `CambiumMigrationStrategy` + `ModelUpgrader`, the `MigrationService` re-baselining the head under maintenance mode while older versions stay readable under the old schema; **large-model partitioning via Tessera** — a `TesseraPartitioningStrategy` splits the library into disjoint containment fragments per a `FragmentationPolicy` (fragment on the book features and each book is its own partition; fragment on `patrons` and each person splits off; nothing fragmenting leaves one partition); a **command-line frontend** — the whole workflow driven through the headless `Cli` one text command at a time (`login` / `share` / `create` / `set` / `commit` / `branch` / `history`), two users collaborating and a stale commit resolved with `update --prefer-local`; a **REST/JSON gateway frontend** — a read-only web console reads the library's head, history, and branches over the framework-agnostic `RepositoryGateway` (`POST /login`, `GET /projects/{id}/…`), inheriting the same authentication and authorization (401 / 403) as every other frontend; **observability** — an operator scrapes the server's `/metrics` endpoint and reads Prometheus-format request counters and live repository gauges (projects, versions), the scrape itself unauthenticated and uncounted; **administration & audit** — privileged operations (metrics, maintenance mode, retention dry-run) go through a role-gated `AdminService` that writes an append-only audit record for each, kept locally and shipped as NDJSON to a SIEM sink, with denied attempts never polluting the trail; **repository mining** — a `RepositoryMiner` reports aggregate history statistics (versions, commits per author, change composition, package sizes) and replays conflict-detection strategies over the stored commits, showing the fine-grained strategy conflicts less than the coarse baseline; a **large-value blob store** — a book's ~1 MB cover scan goes into a content-addressed, streaming, disk-backed `FilesystemBlobStore` (SHA-256, deduplicated) and the model keeps only the compact hash, with identical content stored once and unreferenced blobs reclaimed by GC; **push notifications** — the server publishes a best-effort `VersionEvent` on each commit, so a client reacts by pulling with `update` the moment a peer commits instead of polling on a timer (the push complement to near-real-time polling); and **JDBC persistence & horizontal scale** — the library lives in a shared JDBC datastore and two `RepositoryService` nodes (separate `JdbcPersistenceProvider`s, one shared `JdbcCommitCoordinator`) serve it interchangeably: work on one node is visible on the other, and concurrent commits against the same base serialize fleet-wide so exactly one wins — no lost update across the cluster; and **shared session store & quota** — two secured nodes share a `JdbcSessionStore` (a login on one node authorizes work on the other; a logout clears it everywhere) and a `JdbcIdentityQuota` (a user's per-identity commit budget is enforced across the whole cluster, so they can't dodge it by switching nodes); and **request hardening on a lossy, noisy network** — a client stamps its commit with a `CommitToken` so a retry after a lost response returns the *original* version instead of appending a duplicate (exactly-once), while an abusive client is throttled at the transport edge (a fixed-window `RateLimiter`, checked before routing or authentication → HTTP 429 / `RateLimitedException`) and served again once the window rolls over; and **multi-tenant isolation** — one `SecuredRepositoryService` serves two tenants (Acme, Globex) walled off on both axes a tenant must never leak across: data (a `MapTenantResolver` maps identities to tenants, and a caller from another tenant is refused every read and write through the per-project ACL, the refusal not even confirming a neighbour's project exists) and budget (a tenant-keyed `InMemoryTenantQuota` gives each tenant its own commit ceiling, so one tenant exhausting its budget can't starve the other, while teammates inside a tenant share that one budget); and **per-tenant encryption at rest** — two publisher tenants' libraries share one JDBC datastore but each tenant's bytes are sealed under its own AES-GCM data key (an `EncryptingVersionCodec` over the byte-backed provider, keys behind a `TenantKeyring` KMS seam): the running server round-trips plaintext transparently while the stored `data` column holds ciphertext (proved by a raw `SELECT` against an unencrypted control), and one tenant's history can't be opened with another's key — authenticated decryption rejects the wrong key and any tampering, so a stolen database is inert; and **key rotation** — a tenant's data key rotates online without downtime or an up-front rewrite: each sealed blob is stamped with its key generation, so after `rotate` new writes seal under the new key while old versions still open under a retained one, and when the operator is ready a re-encryption pass (`reencode`) re-seals every version under the current key so the superseded generation can be retired (`retireOldKeys`) — retiring it *before* re-encrypting is shown to correctly strand the old data, and rotation is per tenant, never disturbing another's key; and **key escrow & recovery** — as each data key is minted the keyring wraps it under an escrow *public* key (an `EscrowDepositor`) and parks it in an `EscrowVault` holding only ciphertext, so when the operational keyring is lost the custodian who holds the escrow *private* key (an `EscrowRecoveryAgent`) unwraps the deposits and rebuilds the keyring — every rotated generation restored — and the encrypted-at-rest history reads again; recovery is gated on that one private key (the deposit side and any wrong key are powerless, so a stolen vault is inert) and scoped to the tenant recovered; and a **hardware security module** — the data keys never leave a device boundary: an `HsmTenantKeyring` over a `SoftHsmDevice` (the stand-in for a PKCS#11 token) holds each tenant's key *inside* the device, addressable only by an opaque handle, and runs the seal/open in the device, so plaintext key material never reaches the JVM heap; it drops into the same `EncryptingVersionCodec` seam, and because the only copy of a key lives in the device, shredding it there makes the data unrecoverable — the behavioural proof that the application never held the key, while a stolen database wired to another device can't open a single version; and a **key-usage audit log** — every use of a tenant's data key is recorded to an append-only trail: an `AuditingTenantKeyring` decorates any keyring (in-memory, HSM, escrow-recovered) and writes a `KeyUsageEvent` for each seal on write and open on read, and crucially for each *refused* open (a wrong key or tampered blob), the denial recorded before the exception propagates — the signal a SIEM alerts on; usage is attributed per tenant, and the trail forwards into the server's existing audit-log-shipping pipeline so key use lands as NDJSON in the same SIEM feed as privileged administrative actions; and **key-compromise revocation** — when a data key is found compromised, the operator revokes that generation and it fails *closed*: the keyring refuses to open any blob sealed under a revoked generation even though its key material is still present (a compromised key must not decrypt data one more time), the emergency counterpart to the clean retire path; the safe runbook is rotate → re-encrypt (`reencode`) → revoke, and the active key can't be revoked without rotating to a fresh one first (there would be nothing left to seal with) — revocation is scoped to one tenant's one generation, leaving other tenants and the surviving generations untouched; and **crypto agility** — the layer isn't welded to one algorithm: each key generation is bound to a `CipherSuite` (AES-GCM or ChaCha20-Poly1305, both real authenticated ciphers, with a post-quantum suite dropping in behind the same seam), so migrating algorithms is just rotating to a generation under the new suite — new writes seal with the new algorithm while data sealed under the old one still opens (its generation retained), then a re-encryption pass (`reencode`) migrates everything so the old algorithm can be retired; retiring it before re-encrypting strands the old-algorithm data, the same cautionary rule as key rotation; and a **post-quantum cipher suite** — the migration target the agility seam promised: a `PostQuantumCipherSuite` seals under a hybrid AEAD cascade (an AES-256-GCM leg wrapped by a ChaCha20-Poly1305 leg, the two leg-keys derived from one stored key by HKDF), so an adversary must break *both* primitives to recover plaintext — even a quantum attack that erodes one family leaves the other protecting the data (harvest-now-decrypt-later defence); the library migrates to it with the same rotate → re-encrypt → retire flow, breaking one leg alone is shown to leave the plaintext opaque, and the HKDF derivation is deterministic so a cipher rebuilt from the stored key opens what an earlier instance sealed (a real lattice KEM/AEAD swaps into a leg behind the same seam once the platform ships one)
- `cambium` — Cambium model-evolution adapter over the `ModelUpgrader` seam
- `tessera` — Tessera partitioning adapter over the `FragmentationPolicy` seam
