#!/usr/bin/env bash
# One-time setup for a checkout of Vellum. Idempotent — re-running it is a no-op that reports what is already
# in place, so it is safe to run whenever a build behaves as though a prerequisite went missing.
#
# WHAT THIS IS THE COUNTERPART OF. `.claude/hooks/session-start.sh` does the machine-level installs
# automatically, but only for Claude Code on the web, and it says why: "a developer's machine manages its own
# ~/.m2 and node_modules, and installing into their home directory uninvited would be a surprise." That
# reasoning stands. This script is the same work made deliberate — you ran it, so the consent is explicit.
#
# Usage:
#   tools/setup.sh                 # everything below
#   tools/setup.sh --hooks-only    # just the git hooks (touches nothing outside this checkout)
#   tools/setup.sh --no-plugin     # skip the ~/.m2 install
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$root"

hooks_only=false
plugin=true
for arg in "$@"; do
    case "$arg" in
        --hooks-only) hooks_only=true ;;
        --no-plugin)  plugin=false ;;
        -h|--help)    sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "setup: unknown option $arg (try --help)" >&2; exit 2 ;;
    esac
done

say() { printf '  %-34s %s\n' "$1" "$2"; }
echo "Vellum setup — $root"
echo

# ---- 1. git hooks ------------------------------------------------------------------------------------------
#
# Repo-local config, so this changes nothing outside the checkout. The hook it enables refuses a commit that
# moves a line a falsification-manifest row is anchored on — see docs/design/falsification-manifest.tsv. That
# check already runs in the build; the hook only makes it arrive while the line is still on your screen instead
# of minutes later from a module you were not working in.
current=$(git config --get core.hooksPath || true)
if [ "$current" = ".githooks" ]; then
    say "git hooks" "already pointed at .githooks"
elif [ -n "$current" ]; then
    say "git hooks" "LEFT ALONE — core.hooksPath is '$current', which is yours, not ours"
    echo "      to enable the manifest anchor check as well, see .githooks/pre-commit"
else
    git config core.hooksPath .githooks
    say "git hooks" "core.hooksPath -> .githooks"
fi

if [ "$hooks_only" = true ]; then
    echo
    echo "Done (hooks only)."
    exit 0
fi

# ---- 2. the one out-of-reactor plugin ----------------------------------------------------------------------
#
# The reactor pins a -SNAPSHOT of com.humanfactor.emf:emf-codegen-maven-plugin, which lives in the sibling
# Cambium repo and is published nowhere public. Only the three EMF sample tiers run it, so a server/client/test
# build does not need it — which is why this reports rather than insists when it cannot be installed.
#
# Per machine, not per checkout: a fresh container starts with a cold ~/.m2 and needs it again. That is the
# usual reason a build that worked yesterday fails today.
# Read from the pom that declares it rather than hardcoded here. The README warns this can drift from
# Cambium's release.version, and a setup script asserting a stale number would install the wrong artifact and
# report success — which is worse than not looking.
version=$(sed -n '/<artifactId>emf-codegen-maven-plugin<\/artifactId>/{n;s/.*<version>\(.*\)<\/version>.*/\1/p;}' \
    vellum-sdk-emf-sample-model/pom.xml | head -1)
if [ -z "$version" ]; then
    say "emf-codegen-maven-plugin" "SKIPPED — cannot read its version from vellum-sdk-emf-sample-model/pom.xml"
    plugin=false
    version="(unknown)"
fi
installed="$HOME/.m2/repository/com/humanfactor/emf/emf-codegen-maven-plugin/$version"

vendored="third-party/m2/com/humanfactor/emf/emf-codegen-maven-plugin/$version"

if [ "$plugin" = false ]; then
    say "emf-codegen-maven-plugin" "skipped (--no-plugin)"
elif [ -d "$vendored" ]; then
    # The pinned copy the build resolves through .mvn/maven.config. Installing Cambium's default branch into
    # ~/.m2 would shadow it (~/.m2 is searched first) with a build that may lack what this repository needs.
    say "emf-codegen-maven-plugin" "vendored in third-party/m2 ($version); nothing to install"
elif [ -d "$installed" ]; then
    say "emf-codegen-maven-plugin" "already in ~/.m2 ($version)"
elif ! command -v mvn >/dev/null 2>&1; then
    say "emf-codegen-maven-plugin" "SKIPPED — no mvn on PATH"
else
    say "emf-codegen-maven-plugin" "installing $version from Cambium..."
    clone=$(mktemp -d)
    trap 'rm -rf "$clone"' EXIT
    if git clone --depth 1 -q https://github.com/sdybiec/EMF-Model-Evolution.git "$clone/cambium" \
        && mvn -q -f "$clone/cambium/pom.xml" -pl emf-codegen-maven-plugin -am install -DskipTests; then
        say "emf-codegen-maven-plugin" "installed"
    else
        say "emf-codegen-maven-plugin" "FAILED — see README 'One out-of-reactor dependency'"
        echo "      Only the three EMF sample tiers need it. This still works without it:"
        echo "          mvn -pl repository-integration-tests -am test"
    fi
fi

# ---- 3. what this deliberately does not do -----------------------------------------------------------------
#
# The browser tier is ten npm packages and a long install. Printing the command is more honest than running it
# behind a one-word invitation: a setup script that quietly spends five minutes is one people stop running.
echo
echo "Not done here (say the word yourself):"
echo "  browser tier   npm --prefix vellum-client install && npm --prefix vellum-client run build"
echo "  full suite     mvn test"
echo
echo "Done."
