# Reproducible, multi-stage build for the Vellum server (production-readiness PROD-13).
#
# Pin base images by digest in production (the :tag here is for readability). The build is
# reproducible: Maven resolves the pinned dependency versions in pom.xml offline, and
# SOURCE_DATE_EPOCH + a stripped jar keep the output byte-identical across builds.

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
