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

## Container image

[`deploy/Dockerfile`](../deploy/Dockerfile) is a multi-stage, reproducible build:

- dependencies resolve from the **pinned** versions in `pom.xml` (every dependency is version-pinned; EMF,
  Hessian, servlet, and the logging binding are `provided` — a deployer adds them);
- `SOURCE_DATE_EPOCH` + a JRE base keep the output byte-stable across builds;
- runs **non-root** on a minimal `temurin-17-jre`.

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
| Schema migrations | [schema-migrations.md](schema-migrations.md) |
| Health / drain (probes) | [health-and-drain.md](health-and-drain.md) |
| Logging / tracing / metrics | [logging.md](logging.md) · [tracing.md](tracing.md) · [slos-and-alerting.md](slos-and-alerting.md) |
| Backup / restore / DR | [backup-restore-dr.md](backup-restore-dr.md) |
| Resilience / TLS rotation | [resilience.md](resilience.md) |
