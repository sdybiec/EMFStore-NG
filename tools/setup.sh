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
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$root"

hooks_only=false
for arg in "$@"; do
    case "$arg" in
        --hooks-only) hooks_only=true ;;
        -h|--help)    sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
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

# ---- 2. what this deliberately does not do -----------------------------------------------------------------
#
# The browser tier is ten npm packages and a long install. Printing the command is more honest than running it
# behind a one-word invitation: a setup script that quietly spends five minutes is one people stop running.
echo
echo "Not done here (say the word yourself):"
echo "  browser tier   npm --prefix vellum-client install && npm --prefix vellum-client run build"
echo "  full suite     mvn test"
echo
echo "Done."
