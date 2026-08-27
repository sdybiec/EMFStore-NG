# API docs & deploy artifacts

PROD-13 packages Vellum for reproducible, verifiable deployment: an OpenAPI spec for the HTTP transport, a
container image, a Helm chart, and a supply-chain story.

## OpenAPI

[`deploy/api/openapi.yaml`](../deploy/api/openapi.yaml) is the OpenAPI 3.0 spec for the
`RepositoryHttpServer` routes — login, share/checkout/commit, head/changes/history/branches, lock/unlock,
blob streaming, and the ops endpoints (`/metrics`, `/healthz`, `/readyz`). It documents the session header,
the correlation/trace headers (PROD-03/07), the idempotency key (PROD-14.3), and the full error-status map
(401/402/403/409/413/422/423/429/503) the client reconstructs into typed exceptions.

`OpenApiSpecTest` guards it against drift: it asserts every route the server actually exposes is documented,
so adding a route without documenting it fails the build. Generate client SDKs / rendered docs from the spec
with any OpenAPI generator (`openapi-generator`, Redoc, Swagger UI).

## HTTP server provider (JDK or Jetty)

The HTTP transport runs on one of two interchangeable providers, chosen by `vellum.http.provider` — the same
routing, streaming, TLS rotation, and app-layer protections (rate limiter, load-shedder, drain) on either; only
the socket layer differs:

- **`jetty`** — an embedded **Jetty 12** server, the production provider: **HTTP/2** (h2 negotiated by ALPN over
  TLS, h2c over cleartext) alongside HTTP/1.1, a **real per-connection idle timeout** wired to
  `vellum.request.timeout`, WebSocket **presence**, and TLS with **zero-downtime certificate rotation**
  (`ReloadableSslContext` → Jetty `SslContextFactory`, PROD-12). The client-facing repository port and the
  operator admin port switch together.
- **`jdk`** — the JDK's built-in `com.sun.net.httpserver`. Zero extra dependencies; fine for development, CI, and
  low-traffic internal single nodes, and the deliberate choice for the bundled **Local Vellum** (single-user, so it
  wants the lean, fast host). HTTP/1.1 only, no WebSocket, and its per-request deadline is a coarse process-global
  (`sun.net.httpserver.maxReqTime`).
- **`auto`** (**default**) — resolve against the runtime classpath: use **Jetty when its jars are present** (the
  standalone server ships them), else fall back to the **JDK** host. So a normal server deployment gets Jetty
  automatically, while a lean embed that ships no Jetty jars still boots on the JDK host instead of failing. An
  explicit `jetty`/`jdk` always overrides; the Local Vellum child launcher pins `jdk` explicitly for this reason.

Select it with one config key — no code change:

```sh
VELLUM_HTTP_PROVIDER=jetty   # or jdk, or auto (the default)
```

**Extra dependencies.** Like EMF / Hessian / the servlet API, Jetty is `provided` — the JDK-only core never
pulls it in, which is why the `auto` default degrades to the JDK host when they are absent rather than failing to
boot. A deployment on Jetty (explicitly, or by letting `auto` pick it) puts these on the runtime classpath /
image (all Jetty `12.0.16`):

- `org.eclipse.jetty.ee10:jetty-ee10-servlet` — the Servlet 6 container;
- `org.eclipse.jetty.http2:jetty-http2-server` — the HTTP/2 transport;
- `org.eclipse.jetty:jetty-alpn-server` + `org.eclipse.jetty:jetty-alpn-java-server` — ALPN for h2 over TLS.

Under Jetty the JDK servers are built *handler-only* (they route requests but bind no socket), so exactly one
socket is opened per port. The `RepositoryHttpClient` **negotiates HTTP/2 transparently** — h2 over TLS (ALPN)
or h2c over cleartext against the Jetty provider, falling back to HTTP/1.1 against the JDK provider; the wire
protocol never changes the returned domain objects (`httpVersion()` reports what a call negotiated). The Tier B
edit-view client does the same. HTTP/2 is not limited to the JSON transport: every embedded-Jetty binding builds
its connector from one shared factory (`JettyConnectors`), so the legacy Hessian RPC deployments
(`JettyHessianServer`, `TransformedHessianServer`) speak h2/h2c on the same terms. See the
[config reference](config-reference.md) for the keys and the transport design note for the provider seam.

## Legacy Hessian RPC port (optional)

Beyond the two JSON ports, a node can expose the legacy **Hessian binary-RPC** transport on a third port for
older clients (`RemoteRepositoryService` / `HessianRpcClient`). It is **opt-in and off by default** — set
`vellum.hessian.port` to enable it:

```sh
VELLUM_HESSIAN_PORT=8090                 # a fixed port; omit the var to disable, 0 for an ephemeral one
VELLUM_HESSIAN_TLS_KEYSTORE=/etc/vellum/hessian.p12   # its own keystore (see below)
VELLUM_SECRET_HESSIAN_TLS_PASSWORD=…
```

- It runs on **embedded Jetty** regardless of `vellum.http.provider` (so it pulls in the same Jetty `provided`
  dependencies), and speaks **HTTP/2** like the JSON ports. It fronts the *same* in-process repository the JSON
  port serves, plus its streaming-checkout route.
- It carries its **own TLS keystore** (`vellum.hessian.tls.keystore` / `vellum.hessian.tls.password`),
  independent of the repository and admin keystores — typically an internal-CA certificate.
- **Security posture:** Hessian RPC has **no per-call authentication** (the JSON port's session/ACL layer does
  not apply), so it is an **internal/trusted-network surface only** — never expose it to untrusted clients or
  the public internet. Bind it to an internal interface and gate it at the network layer. The port must differ
  from the repository and admin ports (the launcher rejects a collision); `Node.hessianPort()` reports the
  bound port (`-1` when disabled).

## Container image

> ### ⚠️ `deploy/Dockerfile` predates the reactor split and cannot build this repo
>
> It was last touched before the multi-module carve-up and still assumes a single-module project:
> `COPY src ./src` (there is **no top-level `src/`** — the root `pom.xml` is an aggregator with
> `<packaging>pom</packaging>`) and `COPY --from=build /src/target/repository-*.jar` (the jars are produced
> into each module's own `target/`, and `repository-*` would be ambiguous across a dozen of them).
>
> This went unnoticed because the one CI step that would catch it — `supply-chain.yml`'s `Build image` — is
> gated on `if: startsWith(github.ref, 'refs/tags/')`, so it runs **only on a release tag**. The container
> path is therefore untested on every ordinary commit and would fail at the moment it matters most.
>
> Fixing it is a real decision rather than a typo: the image should almost certainly build from
> `repository-dist` (which already assembles the server distribution) rather than from a root jar that no
> longer exists. Left unfixed here deliberately — this note records the state; choosing what ships is a
> deployment call.

[`deploy/Dockerfile`](../deploy/Dockerfile) is *intended* as a multi-stage, reproducible build:

- dependencies resolve from the **pinned** versions in `pom.xml` (every dependency is version-pinned; EMF,
  Hessian, servlet, and the logging binding are `provided` — a deployer adds them);
- runs **non-root** on a minimal `temurin-17-jre`;
- it sets `ENV SOURCE_DATE_EPOCH=0` before `mvn package`. **That does not make the jar reproducible on its
  own:** Maven does not read `SOURCE_DATE_EPOCH`; timestamp normalisation requires
  `<project.build.outputTimestamp>` in the POM (conventionally `${env.SOURCE_DATE_EPOCH}`), which is set in
  **no** `pom.xml` in this repo. `SOURCE_DATE_EPOCH` does normalise other timestamp-emitting steps in the
  image build; the *jar* is not byte-stable until the POM property is added.

Pin base images by **digest** in production. Sign and attest:

```sh
cosign sign --key <key> ghcr.io/example/vellum@sha256:...          # signed image
syft ghcr.io/example/vellum@sha256:... -o spdx-json > sbom.json     # SBOM
cosign attest --predicate sbom.json --type spdxjson ghcr.io/example/vellum@sha256:...
```

Verify at admission (e.g. a Kyverno/cosign policy) so only signed, attested images run.

## Helm chart

[`deploy/helm/vellum`](../deploy/helm/vellum) deploys a fleet:

- `replicaCount` nodes coordinating via the shared datastore (commit coordinator + lock store);
- config from `VELLUM_*` env and **secrets from a referenced Secret**, never inlined in `values.yaml`
  (PROD-06);
- liveness/readiness probes wired to `/healthz` and `/readyz`, a `preStop` drain hold, and a
  `terminationGracePeriodSeconds` that exceeds it (PROD-04);
- the TLS keystore mounted from a Secret — `ReloadableSslContext` (PROD-12) rotates it without a restart.

```sh
helm install vellum deploy/helm/vellum \
  --set image.tag=@sha256:... \
  --set config.VELLUM_DB_URL=jdbc:postgresql://vellum-db:5432/vellum
```

## Reproducible build & pinned dependencies

- Every dependency in `pom.xml` is version-pinned; the surefire/compiler plugin versions are pinned too.
- Build offline (`mvn -o`) against a warmed local repository for hermeticity.
- `SOURCE_DATE_EPOCH` normalizes timestamps; combined with pinned inputs the jar is reproducible.
- The image is built from pinned base digests, signed, and shipped with an SBOM and attestation.

## Cross-references

| Concern | Doc |
|---|---|
| Config & secrets | [config-reference.md](config-reference.md) |
| HTTP provider seam (JDK / Jetty) | [design/transport-package-structure.md](design/transport-package-structure.md) |
| Schema migrations | [schema-migrations.md](schema-migrations.md) |
| Health / drain (probes) | [health-and-drain.md](health-and-drain.md) |
| Logging / tracing / metrics | [logging.md](logging.md) · [tracing.md](tracing.md) · [slos-and-alerting.md](slos-and-alerting.md) |
| Backup / restore / DR | [backup-restore-dr.md](backup-restore-dr.md) |
| Resilience / TLS rotation | [resilience.md](resilience.md) |
