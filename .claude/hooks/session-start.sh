#!/bin/bash
# SessionStart hook — install the one build-time dependency a fresh container cannot resolve.
#
# The Maven reactor pins com.humanfactor.emf:emf-codegen-maven-plugin, which lives in the sibling Cambium repo
# (EMF-Model-Evolution) and is pinned here as a -SNAPSHOT, so it is not published anywhere public. The three EMF
# sample tiers run it to regenerate the Extended Library sources, so without it a full `mvn test` stops with
#
#   Could not find artifact com.humanfactor.emf:emf-codegen-maven-plugin:jar:<version>
#
# This is per machine rather than per checkout: a fresh container starts with a cold ~/.m2 and hits it even
# though the checkout is unchanged, which makes it look like a build regression rather than a missing
# prerequisite. See "One out-of-reactor dependency" in README.md for the manual recipe this automates.
set -euo pipefail

# Web sessions only: a developer's machine manages its own ~/.m2, and cloning into their home directory
# uninvited would be a surprise.
if [ "${CLAUDE_CODE_REMOTE:-}" != "true" ]; then
  exit 0
fi

PROJECT_DIR="${CLAUDE_PROJECT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
CAMBIUM_URL="https://github.com/sdybiec/EMF-Model-Evolution.git"
CAMBIUM_DIR="$HOME/.cache/vellum/EMF-Model-Evolution"

# The version is read from the pom rather than hardcoded, so that if the sample tiers are ever bumped to a
# newer Cambium the hook follows instead of installing a stale one and leaving the build broken anyway.
VERSION="$(sed -n '/<artifactId>emf-codegen-maven-plugin<\/artifactId>/,/<\/version>/p' \
  "$PROJECT_DIR/vellum-sdk-emf-sample-model/pom.xml" \
  | sed -n 's:.*<version>\(.*\)</version>.*:\1:p' | head -1)"

if [ -z "$VERSION" ]; then
  echo "session-start: could not read the emf-codegen-maven-plugin version from" \
       "vellum-sdk-emf-sample-model/pom.xml — skipping the bootstrap." >&2
  exit 0
fi

JAR="$HOME/.m2/repository/com/humanfactor/emf/emf-codegen-maven-plugin/$VERSION/emf-codegen-maven-plugin-$VERSION.jar"
if [ -f "$JAR" ]; then
  echo "session-start: emf-codegen-maven-plugin $VERSION already installed — nothing to do."
  exit 0
fi

echo "session-start: emf-codegen-maven-plugin $VERSION is missing from ~/.m2; building it from Cambium."

# A bootstrap failure must not block the session. Most work here never touches the sample tiers — the whole
# server + client + integration suite builds without this plugin — so a network blip should cost a warning and
# a documented fallback, not a session that will not start.
bootstrap() {
  if [ -d "$CAMBIUM_DIR/.git" ]; then
    git -C "$CAMBIUM_DIR" pull --ff-only --quiet || true   # best effort; a stale clone may still hold the version
  else
    mkdir -p "$(dirname "$CAMBIUM_DIR")"
    git clone --depth 1 --quiet "$CAMBIUM_URL" "$CAMBIUM_DIR"
  fi

  mvn -q -f "$CAMBIUM_DIR/pom.xml" -pl emf-codegen-maven-plugin -am install -DskipTests
}

if bootstrap && [ -f "$JAR" ]; then
  echo "session-start: installed emf-codegen-maven-plugin $VERSION."
else
  echo "session-start: WARNING — could not install emf-codegen-maven-plugin $VERSION." >&2
  echo "session-start: a full 'mvn test' will fail in the EMF sample tiers. Everything else still builds:" >&2
  echo "session-start:   mvn -pl repository-integration-tests -am test" >&2
  echo "session-start: to retry by hand, see 'One out-of-reactor dependency' in README.md." >&2
fi

exit 0
