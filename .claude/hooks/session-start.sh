#!/bin/bash
# SessionStart hook — install what a fresh container cannot resolve on its own, idempotently.
#
# The browser tier is ten npm packages outside the Maven reactor, and a fresh container has no node_modules for any
# of them, so every typecheck and vitest suite is unrunnable until they are installed. That is per machine rather
# than per checkout: a fresh container hits it even though the checkout is unchanged, which makes it look like a
# regression rather than a missing prerequisite. See "Browser tier (TypeScript)" in README.md for the manual
# recipe this automates.
#
# (There used to be a Maven half, for the codegen plugin, which no remote this build could read served. It is
# ModelForge now, on Maven Central, so Maven resolves it like everything else.)
#
# It is not allowed to block the session. A failure here costs a warning and a documented fallback, not a session
# that will not start: plenty of useful work in this repo does not need it.
set -euo pipefail

# Web sessions only: a developer's machine manages its own ~/.m2 and node_modules, and installing into their
# home directory uninvited would be a surprise. Checked before going async, so a local run stays a silent no-op
# rather than announcing a background job it is not going to run.
if [ "${CLAUDE_CODE_REMOTE:-}" != "true" ]; then
  exit 0
fi

# Run in the background so the session starts immediately. Everything below this line races with the first
# turns of the session: a cold container needs ~2 minutes, and until it finishes the npm scripts have no
# node_modules. That failure names itself clearly, and re-running the command once this has finished is the
# whole remedy.
#
# The timeout is generous on purpose — it is a ceiling, not a delay, and the measured worst case (~110s) was on
# a fast link. Nothing is gained by cutting a slow container off halfway through an install.
#
# This JSON must be the first thing on stdout; the install output that follows is ordinary log.
echo '{"async": true, "asyncTimeout": 600000}'

PROJECT_DIR="${CLAUDE_PROJECT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"

# ---- the browser tier ----------------------------------------------------------------------------------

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

if command -v npm >/dev/null 2>&1; then
  npm_bootstrap || echo "session-start: WARNING — the npm bootstrap exited unexpectedly." >&2
else
  echo "session-start: npm not on PATH; skipping the browser tier." >&2
fi

exit 0
