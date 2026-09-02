# ADR 0001 — Split the Vellum monolith into `core` / `client` / `server` modules

- **Status:** Implemented
- **Date:** 2026-08-08
- **Deciders:** Vellum maintainers
- **Related:** [vellum-offline-client.md § Appendix A](../design/vellum-offline-client.md) (the split-ready boundaries this
  decision cashes in), [server-package-structure.md](../design/server-package-structure.md) (the service surface
  clients call), [transport-package-structure.md](../design/transport-package-structure.md) (the `ServerExchange`
  seam that already divides transport client/server/shared)

---

## Context

Vellum ships as **one Maven module** (`com.humanfactor.emf:repository:0.1.0-SNAPSHOT`, `jar`, Java 17) that
holds client, server, and shared code together. The offline client (`client.workspace.*`) was deliberately built
"split-ready" per the offline-client design note (Appendix A.1, **Option C** — *single module now, boundaries
drawn so a `repository-client` module falls out later*). We now want the project structure to reflect that
dependency shape.

Four facts frame the decision:

1. **The internal DAG is already one-way and acyclic.** In main code `client → server` exists (5 files, ~10
   imports) but `server → client` is **zero**. The domain cluster (`model`, `operation`, `change`, `version`,
   `conflict`, `merge`, `protocol`, `config`, `crypto`, `event`, …) imports neither side. The module graph we
   would enforce is essentially the graph we already have.

2. **The core is already JDK-only.** Only SLF4J is compile-scoped; EMF, Hessian, servlet, and Jetty are all
   `provided`, and EMF is confined to `emf/`+`tessera`+`cambium` rather than smeared through "common."

3. **The one real coupling is the seam's location.** The client↔server contract — the `RepositoryEndpoint`
   interface plus the exceptions/value types thrown across it — physically lives in the **`server`** package. So
   today `client → transport → server` transitively drags the whole server in. The refactor is therefore
   *"extract the contract to a neutral module,"* not *"untangle a knot."*

4. **The payoff is a lean, separately-consumable client artifact.** After the split `repository-client` is
   `core` + `java.net.http` (JDK) — no Jetty, servlet, JDBC, or Hessian on its POM. Downstream apps embedding the
   offline SDK stop inheriting the server's dependency surface.

## Decision

Adopt a **multi-module Maven reactor** whose modules mirror the client/server/common dependency structure, and
reach it through a **strangler sequence that keeps the full test suite green at every step** rather than a
big-bang cut.

### Target module set

| Module | Contents | Depends on | Owns (provided) |
|---|---|---|---|
| **repository-core** | domain (`model`, `operation`, `change`, `version`, `conflict`, `merge`, `protocol`, `config`, `crypto`, `event`, `integrity`, `logging`, `resilience`), the **extracted contract slice** (`RepositoryEndpoint`, `CheckoutResult`, `CommitRejectedException`, `LockToken`/`LockUnavailableException`, `quota.*ExceededException`), transport **wire types** (`Json`, `WireCodec`, `Tls`, `ServerExchange`, `VersionSummary`, HTTP error types, Hessian codec support), `security` value-types + interfaces, shared `admin` DTOs, and the `editsession` view protocol | — (SLF4J only) | — |
| **repository-client** | `client/*`, `client.workspace.*`, the transport **client stubs** (HTTP/JSON) | core | — (JDK `java.net.http`) |
| **repository-server** | `server/*`, admin services, `gateway`, `launch`, `history`, `signing`, `governance`, `migration`, `cambium`, `tessera`, `partition`, `mining`, `blob`, `observability`, `tracing`, `chaos`, `validation`, transport **servers + `transport.jetty.*`**, `security` server impls, the `editsession` **host** | core | Jetty, servlet; JDBC drivers (test) |
| **repository-emf** | `emf/` EMF adapter (and EMF-bound `tessera`/`cambium`) | core | EMF |
| **repository-transport-hessian** *(optional)* | Hessian client + server wire binding | core (+ client/server as used) | Hessian |
| **repository-cli** | CLI frontends | client | — |
| **repository-integration-tests** | the cross-cutting suites that drive client **and** server in-process (`example/*`, transport round-trips, `ServerLauncherTest`, root e2e) | all of the above | — |

Aggregated by a **parent POM** (dependency/plugin management — pinned surefire `3.2.5`, `maven.compiler.release=17`,
`SOURCE_DATE_EPOCH`, the `ci`/`postgres-it` profiles) plus a published **BOM** so downstream pins one version.

### The extractions that any split requires (option-independent, done *before* the reactor exists)

These are the real work; each is a type **relocation**, not a redesign, because the offline-client discipline
kept the couplings thin. Land each as its own green-at-each-step commit (`git mv`, so `blame` survives):

1. **Contract slice → core.** Relocate `RepositoryEndpoint` + the exceptions/value types thrown across it out of
   `server`. This single move unblocks the client and the client-side transport.
2. **Split `transport` three ways** along the existing `ServerExchange` seam: client stubs → client, servers /
   servlets / `transport.jetty.*` → server, wire types → core.
3. **Decompose `editsession`.** *(Landed — `editsession.server` + `ModuleBoundaryTest.theEditSessionViewProtocolStaysNeutral`.)*
   The package straddled all three tiers, so it split three ways: the **host** (`EditSessionHost`, `EditSession`,
   and — since it drives the host — `EditViewProtocol`) → `editsession.server`; the **wire vocabulary** both
   transport tiers speak (`ViewCommand`, `SessionEvent`, `ViewSnapshot`, extracted out of `EditViewProtocol`, and
   `EditSessionUnavailableException`) → the neutral `editsession` core. The `server → client` cycle the host
   would induce (it *constructs and drives* `ProjectSpace`/`ApiChangeRecorder`) was broken by lifting just the
   surface it needs into core interfaces (`SessionEditor`, `EditSessionSpace`) behind an `EditSessionSdkFactory`
   construction seam; the client SDK implements them (`ClientEditSessionSdkFactory`) and the composition root
   wires it in. (The original plan said "`EditViewProtocol` → core"; implementation showed it is host-driving, so
   only its wire DTOs are core.)
4. **Split `security` by content.** *(Landed — `security.server` + `ModuleBoundaryTest.theSecurityContractStaysNeutral`.)*
   Value-types (`SessionId`, `Credentials`, `Role`, `Session`, `Action`, the exceptions), strategy/store
   interfaces (`AuthenticationStrategy`, `AuthorizationStrategy`, `AclStore`, `SessionStore`, `DirectoryBinder`),
   and their in-memory defaults stay in the neutral `security` core; the infrastructure-backed impls — `Jdbc*`
   (JDBC datasource), `Jndi*`/`Ldap*` (directory) — moved to `security.server`. The client tier already imports
   only the value types, so no interface lift was needed here — just the four-file relocation.
5. **Move shared `admin` DTOs → core.** *(Landed — `api.admin` + the admin-services clause in
   `ModuleBoundaryTest.theApiContractDependsOnNeitherClientNorServer`.)* The genuinely-shared DTOs a client or
   the contract reconstructs are in `api.admin`: `Job`/`JobStatus`, `TenantStatus`, `NodeReadiness`/`NodeState`,
   `ProbeResult`, `SnapshotInterval`, `AclGrant`, `AuditEvent`, `AdminNotConfiguredException`. They are
   self-contained (their only domain dependency is core `security.Role`), and no core- or client-tier package
   depends on the `admin` services. *(Correction to the original wording: `NodeHealth` and `HealthProbe` are
   **not** DTOs — `NodeHealth` is a stateful drain-lifecycle monitor and `HealthProbe` a readiness SPI, both live
   admin services. They stay server-tier in `admin.health`; only the value types they exchange — `NodeState`,
   `NodeReadiness`, `ProbeResult` — are the core DTOs, and those already moved.)* The api rule now forbids
   `..api.. → admin..` so a relocated DTO cannot regress into a service.

### Sequence

1. **Enforce in place (A0).** Add an ArchUnit boundary test that fails the build if `client.*` imports `server.*`
   internals or if the core packages import either side. This locks the invariant *before* the moves and catches
   drift during them.
2. **Extract the seams (1–5 above)** as package moves within the single module — suite stays green throughout.
3. **Introduce the reactor:** carve `repository-core`, `-client`, `-server`, `-integration-tests`. With the DAG
   already clean, this is mostly moving directories and writing POMs.
4. **Refine to the full target:** peel `repository-emf`, `repository-transport-hessian`, `repository-cli`.

> **Scaffold landed (steps 3–4, leaf-first).** The reactor now exists: a parent aggregator POM
> (`repository-parent`, packaging `pom`) manages every dependency/plugin version and aggregates the modules;
> the whole codebase moved under **`repository-app`** (the temporary core+client+server bulk, keeping the
> ArchUnit `ModuleBoundaryTest` intact); and the first clean leaf **`repository-cli`** is peeled off, depending
> only on `repository-app`. Rather than the big-bang 4-way cut, we peel leaves first (green at each step). Two
> findings from doing it: (a) the CLI's `InProcessServerConnection` legitimately bridges client + server, so six
> CLI-driving tests moved to `repository-cli`'s test tree (they'd cycle if left in `app`); (b) three repo-shape
> tests (`SupplyChainConfigTest`, the OpenAPI spec tests) read repo-root files by relative path — under the
> reactor each module runs from its own directory, so a `TestRepoRoot` helper resolves the root via `.git`.
> **`repository-emf` peeled.** The EMF adapter ({`emf`,`tessera`,`cambium`}) is now its own module depending on
> `repository-app`, with EMF `provided` — so `repository-app` is Eclipse-free (867 tests, no EMF on its
> classpath). The `GutenbergFixture` coupling was resolved not by rewriting the fixture but by observing that
> *every* consumer is an EMF-building benchmark: the fixture builds its datasets via EMF at runtime (the
> synthetic set is size-parametric, so it can't be pre-serialized to a plain resource), and its consumers are all
> `*BenchmarkTest`s. So the fixture and its benchmarks moved with the EMF test suites (`emf`/`tessera`/`cambium`
> units, plus the cross-cutting `example`/`harvest` integration suites) into `repository-emf`'s test tree — which
> reaches app internals via same-name packages across the module boundary (legitimate in classpath mode) and
> supplies its own Jetty/Hessian/H2 test bindings, since app's `provided` scope is non-transitive.
>
> **`repository-app` carved into `repository-core` / `-client` / `-server`.** The bulk is gone; the reactor is
> now `core → client → server → emf → cli`. Production main split 194 / 75 / 174 files with **zero** cross-tier
> leaks; the ArchUnit boundary rules all hold (`ModuleBoundaryTest` now lives in `repository-server`'s test tree,
> where the classpath spans all three tiers so it can still see every production class). Getting there needed the
> couplings the name-based rules can't see resolved first: `BlobRef` and `ValidationException` → `api` (core);
> `SoftConflictService` → server; and **`TraceContext`/the whole `tracing` package → core** (a client injects the
> W3C traceparent header, a server propagates it — trace context is genuinely shared, JDK-only, so despite the
> ADR table listing `tracing` under server it belongs in core). `transport.hessian` is **distributed** by tier —
> codec → core (the "Hessian codec support" the core row already lists), `hessian.client` → client,
> `hessian.server` → server — which dissolves the `ServerInfo → hessian` / `launch → hessian` references without a
> cycle; the separate optional `repository-transport-hessian` module (which would need an SPI seam so nothing
> depends *back* into hessian) is deferred. Tests co-locate by their highest tier (core-only → core,
> core+client → client, anything server or cross-cutting → server, which test-depends on client to drive it);
> shared repo-shape helpers land in server with their consumers.
>
> **`repository-integration-tests` carved.** The seventh module holds the 131 cross-cutting suites that drive
> more than one tier — the client-against-server transport round-trips (the 44 `repository-server` tests that
> imported a client), the `example`/`harvest`/benchmark suites parked in `repository-emf`, and `ModuleBoundaryTest`
> (which needs every tier's production classes on one classpath, so it moved here and `repository-server` dropped
> its client test-dependency). It has no production code — it depends on all five code modules and hosts only
> tests that belong to none. That leaves `repository-server` (424 tests) and `repository-emf` (50) as genuine
> unit trees. The partition was cleaner than expected: the only shared fixtures (`GutenbergModel`,
> `GutenbergLibrary`, `probe.OutsideDomainType`) turned out to be used solely by integration tests, so they moved
> too with no staying unit left stranded.
>
> **`repository-transport-hessian` stood up — the reactor is complete.** The Hessian binary-RPC binding (codec +
> client stubs + Jetty/servlet server) is now its own optional module depending on core/client/server, plugged in
> through two core SPIs: `RemoteEndpointProvider` (a `ServerInfo` resolves the `HESSIAN` protocol via
> `ServiceLoader`) and `EmbeddedServerProvider` (`ServerLauncher` opens the Hessian port the same way), each
> registered from the binding via `META-INF/services`. Because both `JettyHessianServer` and
> `RemoteRepositoryService` already spoke the neutral `RepositoryEndpoint`, both SPIs live in core referencing
> nothing server-specific. So core/client/server no longer carry a Hessian (Caucho) dependency at all, and a
> deployment opts into the binary wire purely by putting this module on the classpath; absent it, a node
> configured for the Hessian port fails fast with a clear message. A seventh ArchUnit rule
> (`nothingDependsOnTheHessianBindingExceptThroughTheSpi`) locks it: no production class outside
> `transport.hessian` may reference the bindings.
>
> **Correction — `EmbeddedServerProvider` takes a resolver, not an endpoint.** "Both SPIs live in core
> referencing nothing server-specific" was true and, for the server SPI, bought at a price nobody priced. A
> signature of `start(RepositoryEndpoint, …)` is neutral precisely because it cannot ask who the caller is: the
> transport serves one endpoint to everyone, so the port is exactly as safe as whatever the launcher passed —
> and the launcher passed the unguarded `RepositoryService`, one identifier away from the `secured` the JSON
> ports get, in a line that read correctly either way. Neutrality had quietly located the access-control
> decision in a single unreviewed argument. The SPI now takes an `EndpointResolver` (credential → endpoint), so
> the caller's identity is an input the transport must handle and serving everyone the same surface is something
> a deployment asks for by name (`EndpointResolver.fixed`). Core still references nothing server-specific; it
> just no longer makes "no authentication" the path of least resistance.
>
> **ADR 0001 is fully realised.** Eight reactor modules — `core → client → server`, the `emf`/`cli` leaves, the
> optional `transport-hessian` binding, and `integration-tests` — with an ArchUnit-enforced acyclic DAG and the
> full suite (~1189 tests) green across the reactor.
>
> **No split packages, tests included (JPMS-ready).** Production was already split-package-free (every `main`
> package owned by exactly one module); the test trees are now too. Cross-tier tests that had co-located in a
> package another module owns — relying on classpath-mode same-name-package access — moved to a package their own
> module owns: the cross-cutting suites to `…repository.it.*` in `integration-tests`; server tests of server-owned
> classes to `security.server` / `transport.http.server` / `server.codec`. Only one test genuinely needed
> white-box access to a core internal *and* a client type (`ReservationBackedDetectorTest` used package-private
> `conflict.ReservationIndex`): rather than widen the core API, it split — the core-white-box half stays in
> `repository-core` (package `conflict`, where the access is legitimate), the client-gate half became a small
> integration test. Every test package is now declared by exactly one module.

## Options considered

- **A0 — Enforce in place (ArchUnit / `module-info`), stay single-module.** Cheapest; delivers the *guarantee*
  but not a separate client artifact or independent dependency surfaces. **Kept as step 1, not the end state.**
- **A1 — Three modules (`core` ← `client`, `core` ← `server`).** The minimum that yields a publishable client
  artifact. **Adopted as the intermediate milestone.**
- **A2 — Finer split (core / client / server / emf / transport-hessian / cli / integration-tests).** Matches how
  the `provided` dependencies cluster and the module cut the offline-client note already names (A.7). **Chosen as
  the target end state.**
- **A3 — JPMS `module-info.java` only, one jar.** Compile-enforced encapsulation without separate artifacts or
  per-module versioning; can layer onto A1/A2 later. **Not chosen** — it gives encapsulation but not the
  dependency-surface or independent-release payoff.
- **Do nothing.** Rejected: the client SDK keeps advertising the server's `provided` dependency surface, and the
  split-ready discipline slowly rots without a guard.

## Consequences

**Positive**
- `repository-client` becomes `core` + JDK only — no Jetty/servlet/JDBC/Hessian on its POM.
- `provided` dependencies each land in exactly one module, so "what pulls in Jetty/EMF" is legible from the graph.
- The client↔server boundary is compiler-enforced, not convention; the offline-client Option-C bet is realized.
- Per-module SBOMs give sharper provenance than one monolithic SBOM.

**Negative / costs**
- ~130+ cross-cutting tests (`example/` 51, `transport/` 42, launcher + root e2e) can't live in `core`, `client`,
  or `server`; they need `repository-integration-tests`. This is the biggest practical friction.
- More build ceremony: parent POM, BOM, reactor ordering, release choreography.
- `cli` and `emf` straddle client+server and must be their own modules (or land in `-it`), never in `core`.

**Neutral / watch-items**
- `server` fan-in is wide (`history`, `integrity`, `migration`, `mining`, `gateway`, `signing`) but all
  server-side — they stay together; don't mistake them for "common."
- `merge`/`conflict` are consumed by client, not server — keep them in `core` to avoid duplicating server-side
  3-way merge later.

## References

- Offline-client design note, Appendix A (A.1 Option C, A.4 dependency boundaries, A.7 the future module cut):
  [`docs/design/vellum-offline-client.md`](../design/vellum-offline-client.md)
- Service surface clients call: [`docs/design/server-package-structure.md`](../design/server-package-structure.md)
- Transport client/server/shared seam: [`docs/design/transport-package-structure.md`](../design/transport-package-structure.md)
- Build facts: [`pom.xml`](../../pom.xml) (single module; SLF4J compile-scoped; EMF/Hessian/servlet/Jetty `provided`)
