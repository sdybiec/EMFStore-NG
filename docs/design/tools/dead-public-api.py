"""Repo-wide sweep for the shape the falsification found: a public method nothing calls.

`ModelFollower.reconcileNow()` was found by accident — an injection into it changed nothing, because
nothing ran it. That is a detector, not a coincidence, so this asks the question everywhere.

Decidable as stated: a public method in non-test code is a CANDIDATE when its name occurs nowhere in
the tree other than its own declaration — no `name(`, no `.name(`, no `::name`, in Java, TypeScript,
JavaScript, or the docs. Occurrences are counted once over a concatenated corpus rather than by
grepping per method, which is what makes this cheap enough to run.

Excluded, with reasons, because each would be a false positive rather than a finding:
  @Override          the supertype declares it; the call site is on the interface
  interface members  the declaration IS the API; an unimplemented one is a different question
  main / lifecycle   invoked by the JVM or a framework, never by name from source
  record accessors   generated, and named for the component
  reflective names   anything the tree mentions as a string literal

The output is deliberately a distribution first. A detector that fires on hundreds of methods is
reporting that this repository exposes API, not that it is full of dead code — the criterion-1 lesson.
"""
import os
import re
import sys
from collections import Counter, defaultdict

ROOT = "/home/user/EMFStore-NG"
SKIP = {"target", "node_modules", ".git", "dist", "installers", "generated-sources"}
CODE = (".java", ".ts", ".tsx", ".js", ".mjs")
TEXT = CODE + (".md", ".xml", ".yml", ".yaml", ".json", ".properties")


def walk(exts):
    out = []
    for dp, dn, fn in os.walk(ROOT):
        dn[:] = [d for d in dn if d not in SKIP]
        for f in fn:
            if f.endswith(exts):
                out.append(os.path.join(dp, f))
    return out


def read(p):
    return open(p, encoding="utf-8", errors="replace").read()


def is_test(p):
    # The RCP tree is Tycho: its tests live in sibling BUNDLES named `*.tests/src/...`, not in a
    # `/src/test/` directory. Missing that counted 80-odd @Test methods as dead production API and put
    # 86 of 108 candidates in one module -- a big confident number about the wrong thing.
    return ("/src/test" in p or "/src/swt-test" in p or "-test/" in p
            or ".tests/" in p or "@Test" in read(p))


# ---- one pass: every name used as a call, a method reference, or a string literal ------------------
calls = Counter()
refs = Counter()
literals = set()
for p in walk(TEXT):
    t = read(p)
    calls.update(re.findall(r"\b(\w+)\s*\(", t))
    refs.update(re.findall(r"::\s*(\w+)", t))
    literals.update(re.findall(r'"(\w+)"', t))

# ---- public method declarations in non-test Java ---------------------------------------------------
DECL = re.compile(
    r"(?P<ann>(?:@\w+(?:\([^)]*\))?\s+)*)"
    r"public\s+(?!class|interface|enum|record|@)(?:static\s+|final\s+|synchronized\s+|abstract\s+|default\s+)*"
    r"(?:<[^>]+>\s*)?(?P<type>[\w.<>,\[\]?\s]+?)\s+(?P<name>\w+)\s*\(", re.M)

LIFECYCLE = {"main", "run", "call", "close", "toString", "equals", "hashCode", "compareTo", "get", "accept",
             "apply", "test", "iterator", "start", "stop", "init", "destroy", "handle", "service"}

candidates = []
for p in walk((".java",)):
    if is_test(p):
        continue
    t = read(p)
    in_interface = re.search(r"\b(?:public\s+)?interface\s+\w+", t) is not None
    for m in DECL.finditer(t):
        name = m.group("name")
        if "@Override" in m.group("ann"):
            continue
        if name in LIFECYCLE or name in literals:
            continue
        if in_interface and re.search(r"\binterface\s+\w+[^{]*\{[^}]*\b" + re.escape(name) + r"\s*\(", t, re.S):
            continue
        # 1 == this declaration only.
        if calls[name] <= 1 and refs[name] == 0:
            candidates.append((os.path.relpath(p, ROOT), name))

by_module = defaultdict(list)
for rel, name in candidates:
    by_module[rel.split("/")[0]].append((rel, name))

print("public methods in non-test Java with NO call site anywhere in the tree")
print("(no name(, no .name(, no ::name, in .java/.ts/.js/.mjs or the docs)\n")
print("total candidates: %d" % len(candidates))
print("\nby module:")
for mod, rows in sorted(by_module.items(), key=lambda kv: -len(kv[1])):
    print("   %-38s %d" % (mod, len(rows)))

if "--list" in sys.argv:
    print("\n=== candidates")
    for rel, name in sorted(candidates):
        print("   %-72s %s" % (rel, name))
