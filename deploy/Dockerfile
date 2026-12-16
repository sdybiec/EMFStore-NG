# Multi-stage build for the Vellum server (production-readiness PROD-13, PROD-18).
#
# The image ships `repository-dist` — the same standalone distribution as the release tarball, so the
# container and the tarball cannot diverge. That distribution is `repository-server` plus its full runtime
# closure *and* the embedded Jetty jars, which is what makes the default `vellum.http.provider=auto` resolve
# to Jetty (HTTP/2, per-request timeouts, WebSocket presence) rather than the lean JDK host.
#
# Only four modules are built (parent → core → server → dist). The reactor also holds the RCP/Tycho bundles
# and the sample apps; `-pl repository-dist -am` selects the server path and skips all of it.
#
# Reproducibility: jars are timestamp-normalised by `<project.build.outputTimestamp>` in the root pom, which
# is what Maven actually reads — `ENV SOURCE_DATE_EPOCH` alone does nothing, which an earlier version of this
# file wrongly claimed. Pass `--build-arg SOURCE_DATE_EPOCH=<epoch-seconds>` to override the pinned value
# (Maven accepts epoch seconds there); leaving it unset reuses the POM's.
#
# Pin base images by digest in production; the :tag here is for readability.
#
#   docker build -f deploy/Dockerfile -t vellum:dev .
#   docker run --rm -p 8080:8080 -p 8081:8081 vellum:dev
#
# Guarded by ContainerBuildTest, and built + smoke-tested on every CI run (not only on a release tag — that
# gate is why this file could rot through the reactor split unnoticed).

# Both base images are Docker Hub's official images through the public.ecr.aws mirror, which serves the same
# images without Docker Hub's anonymous-pull limits: on 2026-12-16 Docker Hub refused CI's pulls for over an hour.

# ---- build stage ----
FROM public.ecr.aws/docker/library/maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src

# The whole context is copied in one layer rather than staging poms for a dependency-cache layer: `-am` still
# has to read every module the root aggregator lists, so a partial pom copy fails on the modules that are not
# there. .dockerignore keeps the context to sources. For a warm dependency cache across builds, use BuildKit:
# --mount=type=cache,target=/root/.m2 on the RUN below.
COPY . .

# Unset means "use the timestamp pinned in the root pom".
ARG SOURCE_DATE_EPOCH=""
RUN mvn -B -e -DskipTests \
        ${SOURCE_DATE_EPOCH:+-Dproject.build.outputTimestamp=$SOURCE_DATE_EPOCH} \
        -pl repository-dist -am package

# ---- runtime stage ----
FROM public.ecr.aws/docker/library/eclipse-temurin:17-jre AS runtime

# The assembled distribution: bin/vellum-server, lib/*.jar, README.md — the same tree the release tarball
# unpacks to, so the entrypoint below is the same launcher a tarball deployer runs.
COPY --from=build /src/repository-dist/target/vellum-server /opt/vellum

# The launcher arrives non-executable: repository-dist stages bin/ with maven-resources-plugin, which does not
# preserve the mode, and only the assembly descriptor re-applies 0755 — on its way into the tar.gz, not into
# the directory this COPY reads. Without this chmod the image builds cleanly and then dies at start with
# "permission denied", which is why it is a step and not an assumption.
#
# The second half is the non-root user — a fixed uid, so a mounted volume's ownership stays stable across
# image rebuilds.
RUN chmod 0755 /opt/vellum/bin/vellum-server && useradd --system --uid 10001 --no-create-home vellum
USER 10001
WORKDIR /opt/vellum

# Defaults from VellumConfigKeys: the client-facing repository port and the operator admin port. Both serve
# plaintext HTTP until VELLUM_REPOSITORY_TLS_KEYSTORE / VELLUM_ADMIN_TLS_KEYSTORE name a PKCS#12 keystore.
# The admin port is an internal/trusted-network surface — never publish it. See docs/config-reference.md for
# every VELLUM_* key and docs/deployment.md for the port and TLS discussion.
EXPOSE 8080 8081

# The launcher `exec`s the JVM, so it is PID 1 and receives SIGTERM directly — which is what drives the
# NodeHealth drain (begin → stop → complete) on shutdown.
ENTRYPOINT ["/opt/vellum/bin/vellum-server"]
