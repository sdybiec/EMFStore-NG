# Multi-stage build for the Vellum server (production-readiness PROD-13).
#
# !! BROKEN AGAINST THE CURRENT SOURCE LAYOUT — DO NOT TRUST THIS FILE AS-IS !!
#
# It predates the multi-module reactor split and still assumes a single-module project:
#   * `COPY src ./src`  — there is no top-level src/; the root pom.xml is an aggregator
#                         (<packaging>pom</packaging>) and the sources live in repository-*/ modules.
#   * `COPY --from=build /src/target/repository-*.jar`
#                       — jars are produced into each module's own target/, and that glob would be
#                         ambiguous across a dozen of them.
# The image should almost certainly build from `repository-dist`, which already assembles the server
# distribution. That is a deployment decision, so this file is left for whoever makes it.
#
# This went unnoticed because .github/workflows/supply-chain.yml gates its `Build image` step on
# `startsWith(github.ref, 'refs/tags/')` — it runs only on a release tag, never on an ordinary commit.
# Ungating that step is what stops this recurring.
#
# Two further claims this header used to make, both unbacked:
#   * "reproducible ... SOURCE_DATE_EPOCH keeps the output byte-identical" — Maven does not read
#     SOURCE_DATE_EPOCH. Timestamp-normalised jars need <project.build.outputTimestamp> in the POM
#     (conventionally ${env.SOURCE_DATE_EPOCH}); it is set in no pom.xml in this repo.
#   * "a stripped jar" — no jar-stripping/minimizing step is configured anywhere in the build.
#
# Pin base images by digest in production (the :tag here is for readability). Maven does resolve the
# pinned dependency versions from pom.xml offline, which is the one reproducibility claim that holds.

# ---- build stage ----
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
# Warm the dependency cache from the POM first for layer caching.
COPY pom.xml .
RUN mvn -q -e -o dependency:go-offline || mvn -q -e dependency:go-offline
COPY src ./src
# Reproducible timestamps.
ENV SOURCE_DATE_EPOCH=0
RUN mvn -q -o -DskipTests package || mvn -q -DskipTests package

# ---- runtime stage ----
FROM eclipse-temurin:17-jre AS runtime
WORKDIR /app
# A deployer supplies the logging binding + logback.xml and any transport bindings on the classpath.
COPY --from=build /src/target/repository-*.jar /app/vellum.jar
# Non-root.
RUN useradd --system --uid 10001 vellum
USER 10001
EXPOSE 8443
# The main class wires Config (VELLUM_* env + secrets), the datastore, health/drain, and TLS.
ENTRYPOINT ["java", "-jar", "/app/vellum.jar"]
