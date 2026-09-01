#!/usr/bin/env bash
# Falsify one candidate: inject a defect into its production subject, run the test, restore.
#
#   falsify.sh <label> <prod-file> <patch.py> <test-module> <TestClass> [install-module]
#
# Deletes the patched module's compiled output before and after, because cp -p restores an older mtime
# and an incremental build will otherwise keep the class compiled from the injected defect.
#
# ---------------------------------------------------------------------------------------------------
# THE CANARY
#
# "NOT CAUGHT" and "the experiment never ran" are the same output. Three recorded failures of this
# harness produced the first while meaning the second: a swallowed `mvn install` failure left the test
# running against the previously installed jar; a `cp -p` restore put back an older mtime so an
# incremental build kept the injected class; and a patch script whose occurrence count was wrong
# modified nothing at all. Each printed a clean green.
#
# So a negative result is never reported on its own evidence. When the injection is NOT caught, this
# script patches the SAME production file with a deliberate syntax error and re-runs the SAME build and
# test path. That run MUST fail. If it does, the apparatus demonstrably compiles this file and can
# observe a red, so the "not caught" is about the test. If it does not, the apparatus is not reaching
# the file at all and the verdict is INCONCLUSIVE -- never "NOT CAUGHT".
#
# The canary is semantics-free on purpose: it asserts nothing about the subject, only that an edit to
# this file reaches this run. That is exactly the property all three recorded failures violated. It
# also catches a fourth case that had no name before: invoking the harness with a production file in a
# module the test run never rebuilds (PMOD != TMOD with no install module), where nothing could ever be
# falsified.
#
# It runs only on the not-caught path, which is where the principle requires it and where it is free:
# a red needs no positive control, and a syntax error fails the build fast.
#
# Exit: 0 caught, 5 not caught (canary verified), 6 INCONCLUSIVE (apparatus unproven),
#       7 build failed under injection, 8 patch changed nothing, 9 patch failed.
# ---------------------------------------------------------------------------------------------------
set -uo pipefail
LABEL="$1"; PROD="$2"; PATCH="$3"; TMOD="$4"; TCLASS="$5"; IMOD="${6:-}"
# Derived from this script's location (docs/design/tools/), not hard-coded: a harness pinned to one
# machine's checkout path is a harness only one machine can run.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
OUT="${OUTDIR:?}"; mkdir -p "$OUT"
BAK="$OUT/$LABEL.prod.bak"
PMOD="${PROD%%/*}"

cd "$ROOT"

# Build + run the subject test over the currently-on-disk source. Echoes the exit status.
run_subject() {
  local tag="$1"
  rm -rf "$PMOD/target/classes" "$TMOD/target/test-classes"
  if [ -n "$IMOD" ]; then
    mvn -q -pl "$IMOD" -am -DskipTests install > "$OUT/$LABEL.$tag.install.log" 2>&1
    if [ $? -ne 0 ]; then
      echo "BUILD_FAILED"
      return
    fi
  fi
  mvn -pl "$TMOD" -Dtest="$TCLASS" -Dsurefire.failIfNoSpecifiedTests=false test > "$OUT/$LABEL.$tag.log" 2>&1
  echo "$?"
}

restore() {
  cp -p "$BAK" "$PROD"
  rm -rf "$PMOD/target/classes" "$TMOD/target/test-classes"
  if [ -n "$IMOD" ]; then mvn -q -pl "$IMOD" -am -DskipTests install >> "$OUT/$LABEL.restore.log" 2>&1; fi
}

# ---- the injection -------------------------------------------------------------------------------
cp -p "$PROD" "$BAK"
python3 "$PATCH" "$PROD" || { echo "!! $LABEL PATCH FAILED"; cp -p "$BAK" "$PROD"; exit 9; }
if cmp -s "$BAK" "$PROD"; then echo "!! $LABEL patch changed nothing"; cp -p "$BAK" "$PROD"; exit 8; fi

STATUS=$(run_subject inject)
if [ "$STATUS" = "BUILD_FAILED" ]; then
  # Without this the test runs against the PREVIOUSLY INSTALLED jar and reports a green that measured
  # the unpatched code -- the "measured zero vs did not measure" trap, in the falsification harness itself.
  echo "!! $LABEL BUILD FAILED with the injection applied -- the run below would have measured the OLD jar"
  grep -m3 "^\[ERROR\].*\.java" "$OUT/$LABEL.inject.install.log"
  restore
  exit 7
fi

printf "=== %-34s exit=%s\n" "$LABEL" "$STATUS"
grep -E "^\[ERROR\]   $TCLASS|^\[INFO\] Tests run: [0-9]+, F|^\[ERROR\] Tests run: [0-9]+, F" \
     "$OUT/$LABEL.inject.log" | head -4

if [ "$STATUS" -ne 0 ]; then
  restore
  git status --porcelain -- "$PROD"
  exit 0                                   # caught: a red needs no positive control
fi

# ---- the canary: only reached when the injection was NOT caught ----------------------------------
echo "--- $LABEL not caught; running the canary before believing it"
cp -p "$BAK" "$PROD"
printf '\n} // CANARY: deliberate syntax error -- see the header of falsify.sh\n' >> "$PROD"

CANARY=$(run_subject canary)
restore

if [ "$CANARY" = "BUILD_FAILED" ] || { [ "$CANARY" != "0" ] && [ -n "$CANARY" ]; }; then
  echo ">>> NOT CAUGHT — the test did not notice the defect (canary caught, exit=$CANARY:"
  echo "    an edit to $PROD does reach this run, so this verdict is about the test)"
  git status --porcelain -- "$PROD"
  exit 5
fi

cat <<EOF
!!! $LABEL INCONCLUSIVE — NOT a "not caught" result.
    A deliberate syntax error in $PROD did not fail the run (canary exit=$CANARY), so this
    invocation never compiled that file: the green above measured something other than the injection.
    Usual causes: the production module is not rebuilt by this run (PMOD=$PMOD, TMOD=$TMOD,
    install-module='${IMOD:-none}' — pass the install module), or a stale artifact is being resolved.
    Logs: $OUT/$LABEL.canary.log
EOF
git status --porcelain -- "$PROD"
exit 6
