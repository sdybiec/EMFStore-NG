#!/bin/bash
# Runs the allocation histogram against the built classes. Needs `mvn install -DskipTests` first, plus the
# integration-tests test-classes (the Gutenberg fixture lives there), and a classpath file:
#
#   mvn -o -pl repository-integration-tests dependency:build-classpath \
#       -Dmdep.outputFile=/tmp/it-cp.txt -Dmdep.includeScope=test
#
# Small fixed TLABs are the whole point: jdk.ObjectAllocationInNewTLAB fires once per TLAB, so a 2 KiB TLAB
# turns 3.5 MB of allocation into ~1,700 samples instead of ~10.
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$HERE/../.."
CP_FILE="${CP_FILE:-/tmp/it-cp.txt}"
CP="$ROOT/repository-core/target/classes:$ROOT/repository-server/target/classes"
CP="$CP:$ROOT/repository-integration-tests/target/test-classes:$ROOT/repository-integration-tests/target/classes"
CP="$CP:$(cat "$CP_FILE")"
exec java -XX:TLABSize=2048 -XX:-ResizeTLAB -XX:MinTLABSize=2048 \
     -Dbooks="${BOOKS:-4000}" -Diterations="${ITERATIONS:-20}" \
     -cp "$CP" "$HERE/Run.java" "$@"
