# Design note — The transport package, split by protocol binding

**Status:** as-built (the package tree matches this note) · **Scope:** how `transport` was split from a
30-file package into a shared wire core plus two protocol-binding sub-packages, why the clustering axis is the
*binding* (not an SPI triad), and how the one internal-encapsulation case was handled ·
**Related:** [server-package-structure.md](server-package-structure.md) (the sibling decomposition),
[persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md),
[realtime-pubsub-notifications.md](realtime-pubsub-notifications.md); spec §3.2 (client tiers), §14.7
(sessions over a fleet), §16 (transport extension point). **Grounded in**
`transport/{WireCodec,Json,VersionSummary,Tls,TransportException}.java` and the sub-packages
`transport/{http,hessian}`.

---

> **Update — the HTTP binding split by role (ADR 0001, extraction #2).** `transport.http` straddled the
> future client/server module cut (client stubs and JSON servers in one package). It now sub-splits by role:
> **`transport.http.client`** (`Repository`/`Admin`/`EditView` `HttpClient`), **`transport.http.server`**
> (`Repository`/`Admin`/`EditView` `HttpServer` + `JdkServerExchange`), and the three HTTP-status exceptions
> (`NodeDraining`/`PayloadTooLarge`/`RateLimited`) stay in `transport.http` as the shared vocabulary both halves
> throw and reconstruct. Client and server halves depend only on that shared parent and the top-level wire core —
> never on each other — so the reactor assigns `http.client → repository-client`, `http.server → repository-server`,
> `http` (errors) + the top-level wire types `→ repository-core`, each a whole package with no split. The binding
> axis below is unchanged; the role split is a within-binding refinement, and `ModuleBoundaryTest` guards it.
>
> The **`hessian` binding** now splits the same way: **`transport.hessian.client`** (the `Rpc`/`Hybrid`/`Remote`
> clients + `SnapshotStreamClient` + `JavaNetHessianConnectionFactory`), **`transport.hessian.server`** (the
> `Rpc`/`Repository`/`Hybrid`/`Jetty`/`Transformed` servers + the two servlets), and the codec
> (`HessianWire`/`HessianFrames`/`HessianTypeAllowlist`/`HessianDomainSerializerFactory`) stays in
> `transport.hessian` as the shared vocabulary. Two consequences of splitting a package that was designed flat:
> the codec `HessianWire`/`HessianFrames` were **widened from package-private to `public`** (a sub-package client
> and server must both reach them — see the encapsulation note below, now updated), and the `SnapshotStream`
> client↔servlet query-param names were lifted into a shared **`SnapshotStreamProtocol`** at the codec level so
> the client binding does not depend on the server binding. Even though the whole `hessian` binding lands in one
> module (`repository-transport-hessian`), the role split keeps `ModuleBoundaryTest`'s `client ⇏ server` rule
> exception-free across it. See [ADR 0001](../adr/0001-repository-module-split.md).

> **`transport` is a shared wire core with one sub-package per protocol binding.** Where a class lives tells
> you which wire it speaks: HTTP, Hessian, or none (the format-neutral primitives every binding shares).

## The problem, and why the axis differs from `server`

`transport` had grown to **30 files** carrying two complete client/server stacks — a modern HTTP binding and a
legacy Hessian binary-RPC binding — plus the format-neutral wire primitives both share, all in one flat
namespace. Unlike `server`, whose clusters were SPI triads (an interface + `InMemory`/`Jdbc` backends), the
natural seam here is the **protocol binding**: a class either speaks HTTP, speaks Hessian, or is wire-neutral
and used by both. That is the axis the split follows.

## The map

| Package | Files | Concern |
|---------|------:|---------|
| `transport` (top) | 6 | shared wire primitives — `WireCodec` (domain ⇄ neutral map), `Json` (map ⇄ JSON), `VersionSummary` (a read DTO), `Tls` (keystore → `SSLContext`), `TransportException`, and **`ServerExchange`** (the provider-neutral request/response seam) |
| `transport.http` | 10 | the JSON binding — `Admin`/`Repository`/`EditView` client+server pairs, the three HTTP-status exceptions (`NodeDrainingException` 503, `PayloadTooLargeException` 413, `RateLimitedException` 429), and `JdkServerExchange` — the `com.sun.net.httpserver` binding of `ServerExchange`, the only class that touches the JDK HTTP API |

### The HTTP-provider seam (`ServerExchange`)

`RepositoryHttpServer` routes over `ServerExchange` — a transport-neutral view of one request/response
(method, path, headers, a body stream, a response the handler commits) — via a public `handle(ServerExchange)`.
The JDK `com.sun.net.httpserver` provider is one binding (`JdkServerExchange`); an embedded server (Jetty, …)
is a sibling adapter that supplies its own `ServerExchange` and calls the same `handle`, so replacing the
default provider is an adapter, not a rewrite of the routing/streaming/error logic. `ServerExchangeSeamTest`
drives the handlers with a pure in-memory exchange — no JDK HTTP types — to prove the decoupling. All three
JSON servers (`Repository`, `Admin`, `EditView`) route over the seam; `JdkServerExchange` is the only class in
any handler path that touches `com.sun.net.httpserver`.

The embedded **Jetty 12** binding (`transport.jetty`, `provided`/opt-in) is that second provider: `VellumServlet`
adapts a servlet request/response into a `JettyServerExchange` and calls any server's `handle`, and
`JettyHttpServer` stands up the `Server` + `ServerConnector` with **HTTP/2** (h2 negotiated by ALPN over TLS,
h2c over cleartext) alongside HTTP/1.1, TLS via `SslContextFactory` with `ReloadableSslContext` hot-rotation,
and a real per-connection idle timeout for `vellum.request.timeout` — retiring the JDK provider's process-global
`sun.net.httpserver.maxReqTime`. The HTTP/2 modules (`jetty-http2-server`, `jetty-alpn-server`,
`jetty-alpn-java-server`) are `provided`, pulled in only when a deployer wires the Jetty provider.
**`JettyConnectors`** is the single place that builds that connector, so *every* embedded-Jetty binding speaks
the same protocols — the JSON servers via `JettyHttpServer`, and the Hessian RPC servers
(`hessian.JettyHessianServer` / `hessian.TransformedHessianServer`) which call `JettyConnectors` directly, so
they too get HTTP/2 rather than the HTTP/1.1-only connector they built by hand before. `JettyRepositoryTransportTest`
drives the real `RepositoryHttpClient` — full session plus both streaming directions, plaintext and HTTPS —
against a Jetty-hosted `handle`; `JettyEditViewTransportTest` does the same for the Tier B edit-view server; and
`JettyHessianDeploymentTest` asserts h2c (cleartext) and h2 (ALPN over TLS) on the Hessian connector — proving
the embedded server is a drop-in provider on every binding. The JDK server remains the zero-dependency default.

`ServerLauncher` selects the provider with **`vellum.http.provider`** (`jdk` default, or `jetty`): under Jetty
it hosts both the repository and admin ports on `JettyHttpServer` (with `vellum.request.timeout` as the
connector idle timeout), building the JDK servers **handler-only** — `RepositoryHttpServer.handler(...)` /
`AdminHttpServer.handler(...)` route via `handle` but bind no socket and start no worker pool (`start()`/`port()`
throw on them). So a deployment switches to the production provider with one config key, no code change and no
stray sockets.

The launcher can also expose the legacy **Hessian binary-RPC** transport as a third port, opt-in via
**`vellum.hessian.port`** (absent ⇒ off; `0` for an ephemeral bind). When set it stands up a `JettyHessianServer`
on the same in-process `RepositoryService` the JSON port fronts — and, since the service is a `SnapshotSource`,
its streaming-checkout route too — presenting its own **`vellum.hessian.tls.*`** keystore (independent of the
repository and admin ports, so it can carry an internal-CA certificate). Hessian RPC carries no per-call session,
so it is an internal/trusted-network surface, independent of the `vellum.http.provider` choice for the JSON ports
(`Node.hessianPort()` reports the bound port, `-1` when off).
| `transport.jetty` | 4 | the embedded **Jetty 12** (`jakarta.servlet` / EE10, `provided`) HTTP-provider binding of the JSON servers — `JettyServerExchange` (the `ServerExchange` over a servlet request/response), `VellumServlet` (wraps any `RequestHandler`), `JettyHttpServer` (server + TLS/rotation + per-connection timeout), and `JettyConnectors` (the shared HTTP/2 connector factory, also used by the Hessian Jetty servers); serves the same `handle(ServerExchange)` routing as the JDK default |
| `transport.hessian` | 16 | the Hessian binary-RPC binding — the wire stack (`HessianWire`/`Frames`/`TypeAllowlist`/`DomainSerializerFactory`), the `Rpc` client/server, the Jetty/`Transformed`/`Vellum` servlets and connection factory, the `Hybrid` client/server, the `RemoteRepositoryService` client stub, and the `SnapshotStream` pair |

## The dependency DAG — top ← http ← hessian

The split holds because the bindings layer cleanly:

- **Shared core depends on nothing** in transport — `WireCodec`/`Json`/`VersionSummary`/`Tls`/`TransportException`
  are leaves.
- **`http` depends only on the shared core** — its servers encode through `WireCodec`/`Json` and throw
  `TransportException`; no reference to Hessian.
- **`hessian` depends on the shared core and, at one point, on `http`** — `SnapshotStreamServlet` reuses
  `http.RepositoryHttpServer` for the byte-range snapshot route. That is a single directed `hessian → http`
  edge; `http` never reaches back, so there is **no package cycle**.
- **`hessian` depends on `jetty`'s connector factory** — `JettyHessianServer` / `TransformedHessianServer`
  call `jetty.JettyConnectors` for the shared HTTP/2 connector. `jetty` itself depends only on the shared core
  (`RequestHandler`, `ServerExchange`) plus `resilience`, and hosts the JSON servers by the `handle` functional
  reference rather than importing `http`. So `jetty` is a leaf of the binding layer; it never reaches back into
  `http` or `hessian`, and the new `hessian → jetty` edge adds no cycle.

`RemoteRepositoryService` looks like it straddles both — it is named the counterpart of
`http.RepositoryHttpClient` — but that is a javadoc link, not a code edge: it is the Hessian client stub and
belongs wholly to `hessian`. Every cross-package edge is an explicit back-import, so the layering is legible
in the imports rather than hidden by a flat package.

## The one encapsulation case — co-locate the white-box tests

Every extracted `server` type was already `public`, so its tests stayed in the sibling test package
unchanged. `transport.hessian` is different: `HessianWire` and `JavaNetHessianConnectionFactory` are
deliberately **package-private** internals, and four tests reach `HessianWire`'s package-private
`encode`/`decode` (which take a Hessian `SerializerFactory`) as white-box checks. Two ways to keep them
compiling after the move:

1. widen `HessianWire`'s internals to `public` — leaking serializer-level implementation detail to the whole
   repo, or
2. move the white-box tests **into** the `transport.hessian` test package, where same-package access is
   legitimate.

The split takes option 2: `Hessian{Rpc,}TransportTest`, `HybridTlsTransportTest`, and
`JettyHessianDeploymentTest` move beside the code they probe, and the internals stay package-private. A
white-box test belongs in the package it x-rays; when that package moves, the test moves with it.

> **Update — the role split reversed this for the codec (ADR 0001, extraction #2).** Splitting the flat
> `transport.hessian` into `client` / `server` / codec sub-packages means the codec `HessianWire`/`HessianFrames`
> are now genuinely shared *across* sub-packages — a package-private class can't serve a sibling package — so
> they were **widened to `public`** (option 1). The "leaking to the whole repo" cost the flat design avoided is
> now bounded: `hessian` is its own leaf binding (the optional `repository-transport-hessian` module), so
> "visible across the binding" is the honest scope, not "visible everywhere." `JavaNetHessianConnectionFactory`
> stays package-private — it lives in `transport.hessian.client` and only its sibling `HessianRpcClient` uses it.
> The white-box tests need no move now that the codec they probe is `public` (they stay where option 2 put them).

## Preserved behavior

Two extractions, each its own reviewable commit (http first, since hessian depends on it), each a set of
git-detected **renames** — including the four relocated tests — with history intact for `blame`, and each
proven by the full suite green at **882 tests**. No production logic changed: only package declarations,
imports, and the deliberate choice to move tests rather than widen visibility.

## Bottom line

`transport` went from a 30-file flat namespace holding two whole protocol stacks to a five-file shared wire
core over `http` and `hessian`. The invariant mirrors the `server` note's: the top level is the vocabulary
every binding shares, and each wire protocol lives in a package that names it — HTTP and Hessian side by side,
neither entangled with the other.
