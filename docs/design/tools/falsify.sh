#!/usr/bin/env bash
# Falsify one criterion-1 candidate: inject a defect into its production subject, run the test, restore.
#
#   falsify.sh <label> <prod-file> <patch.py> <test-module> <TestClass> [install-module]
#
# Deletes the patched module's compiled output before and after, because cp -p restores an older mtime
# and an incremental build will otherwise keep the class compiled from the injected defect.
set -uo pipefail
LABEL="$1"; PROD="$2"; PATCH="$3"; TMOD="$4"; TCLASS="$5"; IMOD="${6:-}"
ROOT=/home/user/EMFStore-NG
OUT="${OUTDIR:?}"; mkdir -p "$OUT"
BAK="$OUT/$LABEL.prod.bak"
PMOD="${PROD%%/*}"

cd "$ROOT"
cp -p "$PROD" "$BAK"
python3 "$PATCH" "$PROD" || { echo "!! $LABEL PATCH FAILED"; cp -p "$BAK" "$PROD"; exit 9; }
if cmp -s "$BAK" "$PROD"; then echo "!! $LABEL patch changed nothing"; cp -p "$BAK" "$PROD"; exit 8; fi

rm -rf "$PMOD/target/classes" "$TMOD/target/test-classes"
if [ -n "$IMOD" ]; then
  mvn -q -pl "$IMOD" -am -DskipTests install > "$OUT/$LABEL.install.log" 2>&1
  if [ $? -ne 0 ]; then
    # Without this the test runs against the PREVIOUSLY INSTALLED jar and reports a green that measured
    # the unpatched code -- the "measured zero vs did not measure" trap, in the falsification harness itself.
    echo "!! $LABEL BUILD FAILED with the injection applied -- the run below would have measured the OLD jar"
    grep -m3 "^\[ERROR\].*\.java" "$OUT/$LABEL.install.log"
    cp -p "$BAK" "$PROD"; rm -rf "$PMOD/target/classes"
    mvn -q -pl "$IMOD" -am -DskipTests install >> "$OUT/$LABEL.install.log" 2>&1
    exit 7
  fi
fi
mvn -pl "$TMOD" -Dtest="$TCLASS" -Dsurefire.failIfNoSpecifiedTests=false test > "$OUT/$LABEL.log" 2>&1
STATUS=$?

cp -p "$BAK" "$PROD"
rm -rf "$PMOD/target/classes" "$TMOD/target/test-classes"
if [ -n "$IMOD" ]; then mvn -q -pl "$IMOD" -am -DskipTests install >> "$OUT/$LABEL.install.log" 2>&1; fi

printf "=== %-34s exit=%s\n" "$LABEL" "$STATUS"
grep -E "^\[ERROR\]   $TCLASS|^\[INFO\] Tests run: [0-9]+, F|^\[ERROR\] Tests run: [0-9]+, F" "$OUT/$LABEL.log" | head -4
[ "$STATUS" -eq 0 ] && echo ">>> NOT CAUGHT — the sole check did not notice the defect"
cd "$ROOT" && git status --porcelain -- "$PROD"
