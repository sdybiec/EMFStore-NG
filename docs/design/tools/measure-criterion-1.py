"""Measure criterion 1 as reworded: is the behaviour ALSO held by something above this test?

The previous scan proxied this with "only one test file names the subject", which asks a different
question and fired on 63% of the corpus. This decides the criterion as the ledger now states it, by
naming the covering artefact:

  A  a conformance contract bound to two implementations names the subject, or an interface it implements
  B  the merge-parity corpus covers it -- i.e. it is inside MergeCoreBundle's transpiled surface, which is
     exactly the set held to byte-equality against the JS engine
  C  a the engine-soak tier / torture oracle names it
  D  a second production implementation of the same interface exists, so any case list run against the
     interface holds both

Criterion 1 fires only when NONE of A-D hold. Tests whose subject is not a production type at all are
reported separately: "is this the only check on the behaviour" is not a question about them, and pretending
otherwise is how the proxy went wrong in the first place.
"""
import os
import re
import sys
from collections import defaultdict

# The repository root, derived from this file's location (docs/design/tools/) rather than hard-coded:
# a tool pinned to one machine's checkout path is a tool only one machine can run.
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
SKIP_DIRS = {"target", "node_modules", ".git", "dist", "installers"}


def walk(rel, exts):
    out = []
    for dp, dn, fn in os.walk(os.path.join(ROOT, rel)):
        dn[:] = [d for d in dn if d not in SKIP_DIRS]
        for f in fn:
            if f.endswith(exts):
                out.append(os.path.join(dp, f))
    return out


def read(p):
    return open(p, encoding="utf-8", errors="replace").read()


def is_test(path):
    return "/src/test" in path or "/src/swt-test" in path or "-test/" in path


# ---- production index -----------------------------------------------------------------------------
prod, tests = [], []
for p in walk("", (".java",)):
    if is_test(p):
        if "@Test" in read(p):
            tests.append(p)
    else:
        prod.append(p)

DECL = re.compile(
    r"\b(?:public\s+|final\s+|abstract\s+)*(?:class|record|enum)\s+(\w+)[^{]*?"
    r"(?:extends\s+([\w.]+)[^{]*?)?(?:implements\s+([^{]+))?\{", re.S)

implementors = defaultdict(set)          # interface/superclass -> {production classes}
supertypes = defaultdict(set)            # class -> {its declared supertypes}
for p in prod:
    for m in DECL.finditer(read(p)):
        cls = m.group(1)
        sups = []
        if m.group(2):
            sups.append(m.group(2).split("<")[0].split(".")[-1])
        if m.group(3):
            for s in m.group(3).split(","):
                s = s.strip().split("<")[0].split(".")[-1]
                if s:
                    sups.append(s)
        for s in sups:
            implementors[s].add(cls)
            supertypes[cls].add(s)

production_types = set(supertypes) | {c for v in implementors.values() for c in v}
for p in prod:
    for m in re.finditer(r"\b(?:class|interface|record|enum)\s+(\w+)", read(p)):
        production_types.add(m.group(1))

# ---- covering artefacts ---------------------------------------------------------------------------
def blob(paths):
    return "\n".join(read(p) for p in paths)

CONTRACTS = blob(
    [p for p in walk("repository-clientkit-testkit/src/main", (".java",)) if "Contract" in os.path.basename(p)]
    + [p for p in walk("vellum-testkit-web/src", (".ts",))])

PARITY = blob(
    walk("vellum-engine-mergecore/src/main", (".java",))
    + walk("vellum-engine-mergecore/parity", (".mjs",)))

ORACLE_HELPERS = [
    "Backend.java", "BarrierRunner.java", "ClientActor.java", "ConvergenceOracle.java", "EditGenerator.java",
    "HttpTortureRunner.java", "JdbcTortureRunner.java", "LogicalScheduler.java", "ScenarioSpec.java",
    "TortureHarness.java", "TortureShrinker.java"]
ORACLES = blob(
    [p for p in walk("repository-integration-tests/src/test", (".java",))
     if os.path.basename(p) in ORACLE_HELPERS]
    + walk("vellum-client-web/torture", (".mjs",)))


# Platform/marker supertypes. Implementing one of these says nothing about a behaviour being held
# above the test -- the first run disqualified 13 tests on AutoCloseable and Serializable alone, which
# is the same wrong-proxy mistake one level down.
PLATFORM = {
    "AutoCloseable", "Closeable", "Serializable", "Cloneable", "Comparable", "Runnable", "Iterable",
    "Exception", "RuntimeException", "IllegalStateException", "IllegalArgumentException", "IOException",
    "Thread", "Record", "Enum", "Object", "Function", "Supplier", "Consumer", "Predicate", "Comparator",
}

def named_in(text, name):
    return re.search(r"\b" + re.escape(name) + r"\b", text) is not None


BY_LEN = None


def longest_prefix_type(stem):
    """The longest production type name that prefixes the test's stem -- `<Type><Aspect>Test`."""
    global BY_LEN
    if BY_LEN is None:
        BY_LEN = sorted((t for t in production_types if len(t) >= 5), key=len, reverse=True)
    for t in BY_LEN:
        if stem.startswith(t):
            return t
    return None


# ---- decide criterion 1 per test ------------------------------------------------------------------
rows = []
for p in sorted(tests):
    base = os.path.basename(p)[:-5]
    stem = re.sub(r"(SmokeTest|BenchmarkTest|Tests|Test|IT)$", "", base)
    body = read(p)
    subject = stem if stem in production_types else longest_prefix_type(stem)
    if subject and subject != stem and not named_in(body, subject):
        subject = None                                  # prefix match the test itself does not corroborate
    if not subject:
        rows.append((p, base, subject, None, []))       # no production subject
        continue
    held = []
    family = {subject} | supertypes.get(subject, set())
    if any(named_in(CONTRACTS, n) for n in family):
        held.append("A:contract")
    if named_in(PARITY, subject):
        held.append("B:parity")
    if named_in(ORACLES, subject):
        held.append("C:oracle")
    if any(s not in PLATFORM and len(implementors.get(s, ())) >= 2 for s in supertypes.get(subject, ())):
        held.append("D:second-impl")
    rows.append((p, base, subject, len(held) == 0, held))

sole = [r for r in rows if r[3] is True]
held = [r for r in rows if r[3] is False]
nosubj = [r for r in rows if r[3] is None]

print("test sources scanned: %d" % len(rows))
print("  subject is a production type : %d" % (len(sole) + len(held)))
print("  no production subject         : %d   (criterion 1 is not a question about these)" % len(nosubj))
print()
print("CRITERION 1 (measured): fires on %d of %d tests with a production subject = %.0f%%"
      % (len(sole), len(sole) + len(held), 100.0 * len(sole) / max(1, len(sole) + len(held))))
print("  as a share of all %d test sources: %.0f%%" % (len(rows), 100.0 * len(sole) / len(rows)))
print()
why = defaultdict(int)
for r in held:
    for h in r[4]:
        why[h] += 1
print("of the %d held above, by covering artefact (a test may have several):" % len(held))
for k, v in sorted(why.items()):
    print("   %-16s %d" % (k, v))

if len(sys.argv) > 1 and sys.argv[1] == "--list":
    print("\n=== tests where criterion 1 FIRES (sole check on a production behaviour)")
    for p, base, subject, _, _ in sole:
        print("   %-46s subject=%s" % (base, subject))
