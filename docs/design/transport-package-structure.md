# Design note — The transport package, split by protocol binding

**Status:** as-built, audited against the code (see [Audited against the code](#audited-against-the-code) for
what had drifted) · **Scope:** how `transport` was split from a 30-file package into a shared wire core plus
protocol-binding sub-packages, why the clustering axis is the *binding* (not an SPI triad), and how the
internal-encapsulation cases were handled ·
**Related:** [server-package-structure.md](server-package-structure.md) (the sibling decomposition),
[persistence-and-fleet-coordination.md](persistence-and-fleet-coordination.md),
[realtime-pubsub-notifications.md](realtime-pubsub-notifications.md),
[read-only-model-followers.md](read-only-model-followers.md) (gap 2, which added `ServerExchange.detach`);
spec §3.2 (client tiers), §14.7 (sessions over a fleet), §16 (transport extension point). **Grounded in**
`transport/{WireCodec,Json,VersionSummary,Tls,TransportException,TransportHeaders,ServerExchange,`
`RequestHandler,EmbeddedServerProvider,EndpointResolver,EmbeddedServerPolicy,RemoteEndpointProvider}.java` and the sub-packages
`transport/{http,jetty,hessian}`.

---

> **Update — the HTTP binding split by role (ADR 0001, extraction #2).** `transport.http` straddled the
> future client/server module cut (client stubs and JSON servers in one package). It now sub-splits by role:
> **`transport.http.client`** (`Repository`/`Admin`/`EditView` `HttpClient`), **`transport.http.server`**
> (`Repository`/`Admin`/`EditView` `HttpServer` + `JdkServerExchange` + `StaticSite` + `StreamTicketStore`), and
> the three HTTP-status exceptions (`NodeDraining`/`PayloadTooLarge`/`RateLimited`) stay in `transport.http` as
> the shared vocabulary both halves throw and reconstruct. Client and server halves depend only on that shared
> parent and the top-level wire core — never on each other — so the reactor assigns
> `http.client → repository-client`, `http.server → repository-server`, `http` (errors) + the top-level wire
> types `→ repository-core`, each a whole package with no split. The binding axis below is unchanged; the role
> split is a within-binding refinement, and `ModuleBoundaryTest` guards it.
>
> The **`hessian` binding** now splits the same way: **`transport.hessian.client`** (the `Rpc`/`Hybrid`/`Remote`
> clients + `SnapshotStreamClient` + `HessianRemoteEndpointProvider` + `JavaNetHessianConnectionFactory`),
> **`transport.hessian.server`** (the `Rpc`/`Repository`/`Hybrid`/`Jetty`/`Transformed` servers + the two
> servlets + `HessianEmbeddedServerProvider`), and the codec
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

Eight packages across four Maven modules. **No package is split across modules** — that is the invariant the
role splits exist to preserve, and it is what lets the reactor assign each package to exactly one module.

| Package | Module | Files | Concern |
|---------|--------|------:|---------|
| `transport` (top) | `repository-core` | 12 | shared wire primitives — `WireCodec` (domain ⇄ neutral map), `Json` (map ⇄ JSON), `VersionSummary` (a read DTO), `Tls` (keystore → `SSLContext`), `TransportException`, `TransportHeaders` (the `X-Session-Id` every port authenticates with), the provider seam (`ServerExchange` + `RequestHandler`), and the two optional-binding SPIs (`RemoteEndpointProvider`, `EmbeddedServerProvider` + its `EndpointResolver` and `EmbeddedServerPolicy`, which are how an optional server binding authenticates a caller and inherits the edge controls without core knowing what the guard is) |
| `transport.http` | `repository-core` | 3 | the JSON binding's shared vocabulary — the three HTTP-status exceptions (`NodeDrainingException` 503, `PayloadTooLargeException` 413, `RateLimitedException` 429), thrown by the server half and reconstructed by the client half |
| `transport.http.client` | `repository-client` | 3 | the JSON client stubs — `Repository`/`Admin`/`EditView` `HttpClient` |
| `transport.http.server` | `repository-server` | 6 | the JSON servers — `Repository`/`Admin`/`EditView` `HttpServer`, plus `JdkServerExchange` (the `com.sun.net.httpserver` binding of `ServerExchange`), `StaticSite`, and `StreamTicketStore` |
| `transport.jetty` | `repository-server` | 4 | the embedded **Jetty 12** (`jakarta.servlet` / EE10, `provided`) HTTP-provider binding — `JettyServerExchange`, `VellumServlet` (wraps any `RequestHandler`), `JettyHttpServer` (server + TLS/rotation + per-connection timeout + the WebSocket presence mount), and `JettyConnectors` (the shared HTTP/2 connector factory, also used by the Hessian Jetty servers); serves the same `handle(ServerExchange)` routing as the JDK default |
| `transport.hessian` | `repository-transport-hessian` | 6 | the Hessian codec both halves share — `HessianWire`, `HessianFrames`, `HessianTypeAllowlist`, `HessianDomainSerializerFactory`, and the two wire-contract vocabularies: `SnapshotStreamProtocol` (the query-param names) and `HessianPaths` (the six routes) |
| `transport.hessian.client` | `repository-transport-hessian` | 8 | the Hessian client half — `VellumHessianClient` (the facade over all four routes), `HessianRpcClient`, `HybridRepositoryClient`, `RemoteRepositoryService`, `SnapshotStreamClient`, `HessianRemoteEndpointProvider`, `JavaNetHessianConnectionFactory`, `HessianProxies` |
| `transport.hessian.server` | `repository-transport-hessian` | 12 | the Hessian server half — `HessianRpcServer`, `HessianRepositoryServer`, `HybridRepositoryServer`, `JettyHessianServer`, `TransformedHessianServer`, the servlets (`PolicyGuardedServlet` carrying the edge controls and the caller's request context, which all three of `VellumHessianServlet` — mounted once per dispatched interface — `SnapshotStreamServlet` and `HessianStreamServlet` — mounted once per framed route — extend), `RepositoryStreamProtocol`, `RateLimitKey`, and `HessianEmbeddedServerProvider` |

### Which of those a deployment actually runs

The three `transport.hessian*` rows list twenty-six classes. **A launched node reaches twenty-one.** The module
is optional and is entered only through its two SPIs, so "reachable" here means the transitive closure from
`HessianEmbeddedServerProvider` and `HessianRemoteEndpointProvider`, plus `VellumHessianClient` — a client facade
is a composition root, just one that somebody else's `main` builds.

The other five are two self-contained islands, neither adopted:

| Island | Classes | What it is |
|---|---|---|
| Neutral-map dialect | `RemoteRepositoryService`, `HessianRepositoryServer` | each call as a `WireCodec` neutral map inside a Hessian-2 body — the JSON transport's representation, in binary. The interface-proxy dialect was taken instead |
| Alternative hosts | `HessianRpcServer`, `HybridRepositoryServer`, `TransformedHessianServer` | the JDK `com.sun.net.httpserver` hosts for the RPC and streaming routes, for an embedding shipping no Jetty, and the Jetty deployment mounting Caucho's own servlet through an Eclipse-Transformer-ported jar |

The consequence worth stating rather than leaving to be inferred: **an alternative that was not adopted and a
control nobody wired look identical from outside**, and this repository has shipped both — the neutral-map
dialect on one hand and `ReloadableSslContext`, which no composition root built for its whole life, on the other.
That is the defect this section exists to close, and writing it down was not the whole of the fix.

### What writing it down then changed

This section used to describe a third island, the **hybrid dialect**, and say two things about it that were
true when written and are no longer:

- *"The hybrid dialect is a capability the shipped port does not have."* It is now one the shipped port has.
  `JettyHessianServer` mounts `/commit-stream` and `/changes-stream` through `HessianStreamServlet`, so a large
  commit and every `getChanges` move one bounded frame at a time instead of as one buffered graph.
  `HybridRepositoryServer` stayed behind and moved into the alternative-hosts island, because what was left
  undeployed about it was only its host: both hosts now drive one copy of the wire, `RepositoryStreamProtocol`.
- *"`HessianTypeAllowlist` does not guard a running node."* It does. The framed routes carry neutral maps under
  the strict allowlist, so it is now the deserialization guard on two of the port's six routes. The other four
  still declare their allowlist inline in `HessianDomainSerializerFactory`, so a reader looking for how a live
  port refuses a gadget class has two files to look at rather than the wrong one.

The sequence is the point. The hybrid dialect sat unmounted for as long as its absence was invisible; it was
adopted within a day of being a sentence someone could read. **A written-down gap is a gap with an owner** — and
`HessianCompositionReachabilityTest` is what forced the entries to be deleted in the same commit that adopted
them, rather than left behind as notes claiming a deployment does not run code it now runs.
[`HessianCompositionReachabilityTest`](../../repository-integration-tests/src/test/java/com/humanfactor/emf/repository/it/docs/HessianCompositionReachabilityTest.java)
holds this section to the module: a class that is neither reachable nor declared fails the build, a declared one
that becomes reachable fails, and a declaration naming a deleted class fails. It is the composition-root half
that `ProductionControlReachabilityTest` names as missing from its own non-isolation check.

### The HTTP-provider seam (`ServerExchange`)

`RepositoryHttpServer` routes over `ServerExchange` — a transport-neutral view of one request/response — via a
public `handle(ServerExchange)`. The seam carries the request line (method, path, raw query), first-value
header access, the client address, a request-body stream, per-header response mutation, a response the handler
commits (`beginResponse(status, length)`, with `CHUNKED` for a streamed body), `close()`, and **`detach()`**.

`detach()` is the one method a provider may decline. It exists for **held-open** responses — the version-event
SSE stream of [read-only-model-followers.md](read-only-model-followers.md) gap 2 — where the point is to
release the request-serving thread at subscribe time rather than at disconnect. Providers pay differently for
it: the JDK exchange is not bound to the handler thread, so `JdkServerExchange` detaches by setting a flag that
makes `close()` a no-op and handing back `ex::close`; a servlet container *does* complete the response when
`service()` returns, so `JettyServerExchange` calls `startAsync()` with no timeout and hands back
`async::complete`. Both return the same thing: the handle that finishes the exchange, which the caller is then
obliged to run.

The default is `return null` — "this provider cannot detach" — and the caller streams inline on the request
thread instead, which is correct but costs a thread for the connection's life. That default is what makes
`detach()` an *additive* change to the seam rather than a break: a third provider adapter written against the
older contract still compiles and still serves. It is also genuinely exercised, and by an artefact older than
the method: `ServerExchangeSeamTest`'s in-memory `FakeExchange` does not override `detach()`, so every routing
test in it runs the inline path.

`ServerExchangeSeamTest` drives the handlers with that pure in-memory exchange — no JDK HTTP types — to prove
the decoupling. All three JSON servers (`Repository`, `Admin`, `EditView`) route over the seam. **Downstream of
`handle`, nothing touches `com.sun.net.httpserver`**: each JSON server's contact with the JDK API is a
two-line `dispatch(HttpExchange)` that wraps and delegates, plus the `HttpServer`/`HttpsServer` types it uses
to bind a socket in `start()`. (The narrow claim is the true one. `JdkServerExchange` is *not* "the only class
that touches the JDK HTTP API" — eight classes in `src/main` import `com.sun.net.httpserver`, including all
three JSON servers, three Hessian servers, and `ReloadableSslContext`. What is provider-neutral is the routing,
streaming, and error path, which is the property the seam was built for.)

The embedded **Jetty 12** binding (`transport.jetty`, `provided`/opt-in) is the second provider: `VellumServlet`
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
the embedded server is a drop-in provider on every binding.

`ServerLauncher` selects the provider with **`vellum.http.provider`**, whose default is **`auto`**: an explicit
`jetty` or `jdk` always wins, and anything else resolves against the runtime classpath — embedded Jetty when its
jars are present, else the zero-dependency JDK `com.sun.net.httpserver` host. So the standalone distribution
(which ships the Jetty jars) defaults to Jetty and gets HTTP/2, real per-request timeouts, and WebSocket
presence, while a lean embed that ships no Jetty degrades to the JDK host rather than failing to boot. **The JDK
server is the fallback, not the default** — it was the default before the `auto` resolution landed, and the
distinction matters to anyone reading a deployment's behaviour off this note. Under Jetty the launcher hosts
both the repository and admin ports on `JettyHttpServer` (with `vellum.request.timeout` as the connector idle
timeout), building the JDK servers **handler-only** — `RepositoryHttpServer.handler(...)` /
`AdminHttpServer.handler(...)` route via `handle` but bind no socket and start no worker pool (`start()`/`port()`
throw on them). So a deployment switches provider with one config key, no code change and no stray sockets.

The launcher can also expose the legacy **Hessian binary-RPC** transport as a third port, opt-in via
**`vellum.hessian.port`** (absent ⇒ off; `0` for an ephemeral bind). When set it stands up a `JettyHessianServer`
on the same in-process `RepositoryService` the JSON port fronts — and, since the service is a `SnapshotSource`,
its streaming-checkout route too — presenting its own **`vellum.hessian.tls.*`** keystore (independent of the
repository and admin ports, so it can carry an internal-CA certificate). Hessian RPC carries no per-call session,
so it is an internal/trusted-network surface, independent of the `vellum.http.provider` choice for the JSON ports
(`Node.hessianPort()` reports the bound port, `-1` when off).

## The dependency DAG — top ← http ← jetty ← hessian

The split holds because the bindings layer cleanly:

- **Shared core depends on nothing** in transport — `WireCodec`/`Json`/`VersionSummary`/`Tls`/`TransportException`,
  the seam pair `ServerExchange`/`RequestHandler`, and the two SPIs are all leaves. The SPIs reach only
  `api.RepositoryEndpoint`.
- **`http` depends only on the shared core** — its servers encode through `WireCodec`/`Json` and throw
  `TransportException`; no reference to Hessian, and `http.client` and `http.server` never reference each other.
- **`jetty` depends on the shared core and on `presence`** — `RequestHandler`, `ServerExchange`,
  `TransportException`, `resilience.ReloadableSslContext`, and (through `JettyHttpServer.withPresence`) the
  `presence` package's `PresenceHub`, `PresenceAuthorizer`, `StreamTicketResolver`, and
  `PresenceWebSocketServlet`. **That last edge is written fully-qualified rather than imported**, which keeps it
  out of the import list — the one place in this tree where the layering is *not* legible in the imports, and
  worth knowing when reading the file. `jetty` does not reach into `http` or `hessian`: it hosts the JSON
  servers by the `handle` functional reference, never by importing them.
- **`hessian` depends on the shared core, on `jetty`, and — at one javadoc-shaped point — on `http.client`.**
  `JettyHessianServer` / `TransformedHessianServer` call `jetty.JettyConnectors` for the shared HTTP/2
  connector. The single `hessian → http` reference left is `RemoteRepositoryService`'s import of
  `http.client.RepositoryHttpClient`, used only in a `{@link}` naming it as the binary counterpart — no
  runtime call, but a real compile-time import, and `repository-transport-hessian` does depend on
  `repository-client` in its POM.

Every edge runs one way, so there is **no package cycle** and no module cycle.
`SnapshotStreamServlet` — which once reached back into `http.RepositoryHttpServer` for the byte-range snapshot
route — no longer does: it serves the route itself over `server.snapshot.SnapshotSource` and the shared
`SnapshotStreamProtocol` param names. That was the point of lifting the protocol constants to the codec level.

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

Two extractions, each its own reviewable commit (http first, since hessian depended on it at the time), each a
set of git-detected **renames** — including the four relocated tests — with history intact for `blame`. No
production logic changed in either: only package declarations, imports, and the deliberate choice to move tests
rather than widen visibility. Each was proven by the full suite green **at 882 tests, which is the count as of
those commits** — a historical record of what the extractions preserved, not a current figure. The reactor has
grown a long way past it since; read the suite size off the build, never off this line.

## Bottom line

`transport` went from a 30-file flat namespace holding two whole protocol stacks to a **nine-file shared wire
core** over `http`, `jetty`, and `hessian`, each of the three bindings sub-split by role where a module cut runs
through it. The invariant mirrors the `server` note's: the top level is the vocabulary every binding shares, and
each wire protocol lives in a package that names it — HTTP and Hessian side by side, neither entangled with the
other, and the provider binding for HTTP interchangeable underneath both.

## Audited against the code

Re-read against `src/main` after the gap-2 stream-detach work. The package tree had drifted from the note in
eleven places; all are corrected above. Recording them because the pattern is more useful than the list:

**My own recent changes left it stale.** The seam section enumerated `ServerExchange` as "method, path,
headers, a body stream, a response the handler commits" and never mentioned `detach()` — added days earlier by
this same programme of work, and the one seam method a provider adapter may decline. This is the third note in
a row where the audit's largest finding was the *previous* change's documentation debt. The lesson generalises:
a change that adds a method to a seam has not landed until the note describing that seam says so.

**Every file count was wrong, and the note contradicted itself about one of them.** The table said the top-level
package held 6 files; the bottom line called it a "five-file shared wire core"; it holds 9. `transport.http` was
listed at 10 (a pre-split shape) against an actual 3 + 3 + 6 across three packages; `transport.hessian` at 16
against 19 across three. The three-way disagreement between the table, the bottom line, and the code is the
tell: **a number stated twice in one document will eventually disagree with itself, because nothing checks
prose against prose any more than it checks prose against code.** The counts are now stated once, in one table,
with the module each package lands in — the fact that actually constrains them.

**The table described the tree the update block above it had already replaced.** The role split was written up
in prose in a block at the top of the note, and then the map beneath it tabulated the flat pre-split packages.
A note can carry its own history in update blocks *or* keep a live map, but the map has to be the thing the
updates edit, not a fossil they sit above.

**The table was structurally broken.** Two rows opened it, forty lines of prose interrupted, and two more rows
resumed after — which renders as a table that stops early and two lines of literal pipe-text further down. It
almost certainly rendered that way for a long time without anyone noticing, because the reader who spots it is
the reader who was going to trust the counts anyway.

**Two claims about edges were exactly inverted.** The note said `SnapshotStreamServlet` reuses
`http.RepositoryHttpServer` (that edge is gone — the servlet serves the route itself over `SnapshotSource` and
`SnapshotStreamProtocol`), and said `RemoteRepositoryService`'s tie to `http.RepositoryHttpClient` "is a javadoc
link, not a code edge" (it is an `import`, and the only surviving `hessian → http` reference). The DAG's shape
was right; both of its supporting facts were wrong. A conclusion that survives the death of its evidence is
still a claim nothing checks.

**The one dependency the imports don't show.** `transport.jetty` now depends on `presence` through
`JettyHttpServer.withPresence`, written with fully-qualified names, so the import block does not reveal it —
directly against this note's own closing principle that "the layering is legible in the imports." Named
explicitly above rather than quietly corrected, because the discrepancy is the interesting part.

**A default flipped underneath the prose.** `vellum.http.provider` defaults to `auto` (classpath-resolved,
Jetty-preferred), not to `jdk`; "the JDK server remains the zero-dependency default" was true when written and
is now backwards for every standalone deployment.

**An over-broad claim next to a true narrow one.** The table called `JdkServerExchange` "the only class that
touches the JDK HTTP API" while the section below it made the accurate, narrower claim ("the only class in any
handler path"). Eight `src/main` classes import `com.sun.net.httpserver`, including all three JSON servers —
they bind sockets with it. The narrow phrasing is now used in both places.

**A historical measurement that read as a live one.** "the full suite green at 882 tests" was an honest record
of the extraction commits, but nothing in the sentence said so, and the reactor is far past it. Now marked as
of-those-commits, with the instruction to read the current figure off the build.

**The sweep after the fix, which is where a correction earns its width.** Grepping the corrected claims across
the docs tree found three more places carrying them. `docs/design/README.md` and the rendered
`design-notes-index.html` both summarise this note and both repeated the "five-file" figure and the incomplete
`top ← http ← hessian` DAG — fixed here. `presence-websocket-channel.md` said presence runs "only under
`vellum.http.provider=jetty`" and called Jetty "the production, **opt-in** host", which the `auto` default
retired; fixed there too, and worth flagging that *this note's own audit two rounds ago did not catch it*,
because that audit scoped to the presence code and the stale fact lived in `ServerLauncher`. A cross-cutting
default drifts through every note that mentions it, and only a grep spanning the tree finds them all.

**The follow-up pass, and what chasing one number turned up.** Two siblings carried the same unqualified
**"882 tests"** sentence — [server-package-structure.md](server-package-structure.md) and
[admin-package-structure.md](admin-package-structure.md) — and both have since been audited the same way. The
number checked out (the extraction commits `6fd240a` and `90e2e5b` record it verbatim) and is now marked
historical in both. But going in after it found the *same* defect this note had, in both notes: six of eight
counts wrong in `server`, four of seven in `admin`, tables still naming types that had relocated to `api.*`,
and an entire eighth sub-package (`server.tag`) missing from a note that said "seven" in two places. **The
trivial discrepancy was the thread that led to the substantive ones** — which is the argument for pulling on
one even when it looks like a pedantic fix.

**The operator docs were right the whole time.** `deployment.md` and `config-reference.md` both document
`vellum.http.provider=auto` correctly, with the classpath-resolution rule spelled out. Only the design notes had
drifted. That asymmetry is informative: the operator-facing pages are consulted when a deployment misbehaves, so
they get corrected under pressure, while a design note is read once at design time and then trusted. **The
artefact nobody re-reads is the artefact that rots**, which is the argument for auditing these on a schedule
rather than on suspicion.

**What was already right**, and worth stating so the audit is not only a defect list: the binding axis, the
acyclicity of the DAG, the `transport.jetty` count of 4, the encapsulation narrative and both its updates
(`HessianWire`/`HessianFrames` are `public`, `JavaNetHessianConnectionFactory` is still package-private), the
no-package-split-across-modules invariant, and every artefact the note names — `ServerExchangeSeamTest`,
`ModuleBoundaryTest`, `JettyRepositoryTransportTest`, `JettyEditViewTransportTest`, `JettyHessianDeploymentTest`,
`HybridTlsTransportTest`, `Hessian{Rpc,}TransportTest`, `JettyConnectors`, `SnapshotStreamProtocol` — exists,
where the note says it does.
