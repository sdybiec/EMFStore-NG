#!/bin/bash
# SessionStart hook — install what a fresh container cannot resolve on its own. Two halves, both idempotent:
#
#   1. The Maven reactor pins com.humanfactor.emf:emf-codegen-maven-plugin, which lives in the sibling Cambium
#      repo (EMF-Model-Evolution) and is pinned here as a -SNAPSHOT, so it is not published anywhere public.
#      The three EMF sample tiers run it to regenerate the Extended Library sources, so without it a full
#      `mvn test` stops with
#
#        Could not find artifact com.humanfactor.emf:emf-codegen-maven-plugin:jar:<version>
#
#   2. The browser tier is ten npm packages outside the Maven reactor, and a fresh container has no
#      node_modules for any of them, so every typecheck and vitest suite is unrunnable until they are installed.
#
# Both are per machine rather than per checkout: a fresh container hits them even though the checkout is
# unchanged, which makes them look like regressions rather than missing prerequisites. See "One out-of-reactor
# dependency" and "Browser tier (TypeScript)" in README.md for the manual recipes this automates.
#
# Neither half is allowed to block the session. A failure here costs a warning and a documented fallback, not a
# session that will not start: plenty of useful work in this repo needs neither.
set -euo pipefail

# Web sessions only: a developer's machine manages its own ~/.m2 and node_modules, and installing into their
# home directory uninvited would be a surprise. Checked before going async, so a local run stays a silent no-op
# rather than announcing a background job it is not going to run.
if [ "${CLAUDE_CODE_REMOTE:-}" != "true" ]; then
  exit 0
fi

# Run in the background so the session starts immediately. Everything below this line races with the first
# turns of the session: a cold container needs ~2 minutes, and until it finishes a full `mvn test` can still
# fail on the missing plugin and the npm scripts still have no node_modules. Both failures name themselves
# clearly, and re-running the command once this has finished is the whole remedy.
#
# The timeout is generous on purpose — it is a ceiling, not a delay, and the measured worst case (~110s) was on
# a fast link. Nothing is gained by cutting a slow container off halfway through an install.
#
# This JSON must be the first thing on stdout; the install output that follows is ordinary log.
echo '{"async": true, "asyncTimeout": 600000}'

PROJECT_DIR="${CLAUDE_PROJECT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
CAMBIUM_URL="https://github.com/sdybiec/EMF-Model-Evolution.git"
CAMBIUM_DIR="$HOME/.cache/vellum/EMF-Model-Evolution"

# ---- 1. the Maven plugin Cambium owns ---------------------------------------------------------------------

maven_bootstrap() {
  # The version is read from the pom rather than hardcoded, so that if the sample tiers are ever bumped to a
  # newer Cambium the hook follows instead of installing a stale one and leaving the build broken anyway.
  local version jar
  version="$(sed -n '/<artifactId>emf-codegen-maven-plugin<\/artifactId>/,/<\/version>/p' \
    "$PROJECT_DIR/vellum-sdk-emf-sample-model/pom.xml" \
    | sed -n 's:.*<version>\(.*\)</version>.*:\1:p' | head -1)"

  if [ -z "$version" ]; then
    echo "session-start: WARNING — could not read the emf-codegen-maven-plugin version from" \
         "vellum-sdk-emf-sample-model/pom.xml; skipping." >&2
    return 0
  fi

  # The vendored copy (third-party/m2, a local-repository tail) is the one the build is pinned to. ~/.m2 is
  # searched first, so installing whatever Cambium's default branch holds would shadow it with a build that need
  # not match the pinned one (before 2026-11-21 it lacked generatorAdapterFactories) — and Maven only warns about
  # an unknown parameter, so the Vellum editor regen would quietly generate EMF's editor instead.
  if [ -f "$PROJECT_DIR/third-party/m2/com/humanfactor/emf/emf-codegen-maven-plugin/$version/emf-codegen-maven-plugin-$version.jar" ]; then
    echo "session-start: emf-codegen-maven-plugin $version is vendored in third-party/m2; nothing to install."
    return 0
  fi

  jar="$HOME/.m2/repository/com/humanfactor/emf/emf-codegen-maven-plugin/$version/emf-codegen-maven-plugin-$version.jar"
  if [ -f "$jar" ]; then
    echo "session-start: emf-codegen-maven-plugin $version already installed."
    return 0
  fi

  echo "session-start: emf-codegen-maven-plugin $version missing from ~/.m2; building it from Cambium."
  if install_cambium && [ -f "$jar" ]; then
    echo "session-start: installed emf-codegen-maven-plugin $version."
  else
    echo "session-start: WARNING — could not install emf-codegen-maven-plugin $version." >&2
    echo "session-start:   a full 'mvn test' will fail in the EMF sample tiers; everything else still builds:" >&2
    echo "session-start:     mvn -pl repository-integration-tests -am test" >&2
    echo "session-start:   to retry by hand, see 'One out-of-reactor dependency' in README.md." >&2
  fi
}

install_cambium() {
  if [ -d "$CAMBIUM_DIR/.git" ]; then
    git -C "$CAMBIUM_DIR" pull --ff-only --quiet || true   # best effort; a stale clone may still hold the version
  else
    mkdir -p "$(dirname "$CAMBIUM_DIR")"
    git clone --depth 1 --quiet "$CAMBIUM_URL" "$CAMBIUM_DIR"
  fi
  mvn -q -f "$CAMBIUM_DIR/pom.xml" -pl emf-codegen-maven-plugin -am install -DskipTests
}

# ---- 2. the browser tier ----------------------------------------------------------------------------------

# In dependency order, mirroring .github/workflows/web-ci.yml. The first three are marked `build` because the
# packages after them consume their dist/ through `file:` dependencies — installing without building leaves
# every downstream typecheck resolving against a directory that does not exist yet.
NPM_PACKAGES=(
  "vellum-client-web:build"
  "vellum-testkit-web:build"
  "vellum-react-web:build"
  "vellum-svelte-web:"
  "vellum-vue-web:"
  "vellum-desktop:"
  "vellum-example-spa:"
  "vellum-example-spa-svelte:"
  "vellum-example-spa-vue:"
  "vellum-create-app:"
)

npm_bootstrap() {
  local entry pkg wants_build dir failed=0 installed=0 skipped=0

  for entry in "${NPM_PACKAGES[@]}"; do
    pkg="${entry%%:*}"
    wants_build="${entry##*:}"
    dir="$PROJECT_DIR/$pkg"

    [ -f "$dir/package.json" ] || continue          # a package that moved or went away is not an error here

    # `node_modules` present is the idempotence check, so a warm container skips the whole tier in ~0s and the
    # cached image keeps its value.
    if [ -d "$dir/node_modules" ]; then
      skipped=$((skipped + 1))
      continue
    fi

    # `npm ci` rather than `npm install`: it is what web-ci runs, and it never rewrites package-lock.json.
    # An install that quietly re-resolved a lockfile would show up as unexplained working-tree changes in a
    # session that had not touched the browser tier at all.
    if npm --prefix "$dir" ci --no-audit --no-fund --loglevel=error \
       && { [ "$wants_build" != "build" ] || npm --prefix "$dir" run build --silent; }; then
      installed=$((installed + 1))
    else
      failed=$((failed + 1))
      echo "session-start: WARNING — npm bootstrap failed for $pkg." >&2
    fi
  done

  echo "session-start: browser tier — $installed installed, $skipped already present, $failed failed."
  if [ "$failed" -gt 0 ]; then
    echo "session-start:   affected packages' typecheck/vitest will not run until reinstalled by hand:" >&2
    echo "session-start:     npm --prefix <package> ci && npm --prefix <package> run build" >&2
  fi
}

maven_bootstrap || echo "session-start: WARNING — the Maven bootstrap exited unexpectedly." >&2

if command -v npm >/dev/null 2>&1; then
  npm_bootstrap || echo "session-start: WARNING — the npm bootstrap exited unexpectedly." >&2
else
  echo "session-start: npm not on PATH; skipping the browser tier." >&2
fi

exit 0
