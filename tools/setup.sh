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
#   tools/setup.sh --no-plugin     # skip the ~/.m2 install of the codegen plugin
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
# The reactor pins com.humanfactor.modelforge:modelforge-maven-plugin (ModelForge), which is published only to a
# GitHub Packages registry that needs a token even to read. Only the three EMF sample tiers and
# repository-rcp/emf-codegen run it, so a server/client/test build does not need it — which is why this reports
# rather than insists when it cannot be installed.
#
# It is vendored in third-party/m2, so this normally has nothing to do. The fallback, for a checkout whose
# vendored copy is missing, builds the pinned release from its tag; per machine, not per checkout.
# Read from the pom that declares it rather than hardcoded here, so a bump of the pom is followed rather than
# contradicted.
version=$(sed -n '/<artifactId>modelforge-maven-plugin<\/artifactId>/{n;s/.*<version>\(.*\)<\/version>.*/\1/p;}' \
    vellum-sdk-emf-sample-model/pom.xml | head -1)
if [ -z "$version" ]; then
    say "modelforge-maven-plugin" "SKIPPED — cannot read its version from vellum-sdk-emf-sample-model/pom.xml"
    plugin=false
    version="(unknown)"
fi
installed="$HOME/.m2/repository/com/humanfactor/modelforge/modelforge-maven-plugin/$version"

vendored="third-party/m2/com/humanfactor/modelforge/modelforge-maven-plugin/$version"

if [ "$plugin" = false ]; then
    say "modelforge-maven-plugin" "skipped (--no-plugin)"
elif [ -d "$vendored" ]; then
    # The pinned copy the build resolves through .mvn/maven.config, and the one VendoredPluginTest pins by hash.
    # ~/.m2 is searched first, so an install would shadow it with a rebuild, which is a different jar.
    say "modelforge-maven-plugin" "vendored in third-party/m2 ($version); nothing to install"
elif [ -d "$installed" ]; then
    say "modelforge-maven-plugin" "already in ~/.m2 ($version)"
elif ! command -v mvn >/dev/null 2>&1; then
    say "modelforge-maven-plugin" "SKIPPED — no mvn on PATH"
else
    say "modelforge-maven-plugin" "installing $version from ModelForge's v$version tag..."
    clone=$(mktemp -d)
    trap 'rm -rf "$clone"' EXIT
    if git clone --depth 1 --branch "v$version" -q https://github.com/sdybiec/ModelForge.git "$clone/modelforge" \
        && mvn -q -f "$clone/modelforge/pom.xml" -Prelease install -DskipTests; then
        say "modelforge-maven-plugin" "installed"
    else
        say "modelforge-maven-plugin" "FAILED — see README 'One out-of-reactor dependency'"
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
