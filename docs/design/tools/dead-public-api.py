"""Repo-wide sweep for the shape the falsification found: a public method nothing calls.

`ModelFollower.reconcileNow()` was found by accident — an injection into it changed nothing, because
nothing ran it. That is a detector, not a coincidence, so this asks the question everywhere.

Decidable as stated: a public method in non-test code is a CANDIDATE when its name occurs nowhere in
the tree's CODE other than its own declaration — no `name(`, no `.name(`, no `::name`, in Java,
TypeScript or JavaScript. Occurrences are counted once over a concatenated corpus rather than by
grepping per method, which is what makes this cheap enough to run.

Excluded, with reasons, because each would be a false positive rather than a finding:
  @Override          the supertype declares it; the call site is on the interface
  bodiless decls     an abstract or interface method: the declaration IS the API, and an unimplemented
                     one is a different question. Tested by "does it end in `;` rather than `{`", not by
                     "is this file an interface" -- the old heuristic scanned to the first `}` and so
                     swallowed methods on classes NESTED inside an interface, which have bodies and are
                     ordinary code. It only stopped doing so by accident, because a `}` inside a javadoc
                     happened to end its scan early; blanking comments exposed it.
  main / lifecycle   invoked by the JVM or a framework, never by name from source
  record accessors   generated, and named for the component
  reflective names   anything code or CONFIG mentions as a string literal (plugin.xml, .properties)

**Prose is not a call site, and the first version of this scan believed it was.** It counted `.md`
files in the same corpus as code, so a method named `foo()` in any document was scored as called. That
inverted the tool on its most valuable finding: `ResidencyRegistry.requireServable` was documented in
`governance.md` as "called before serving a tenant", with a `residency.requireServable(...)` sample
right above it, and called by nothing — and the sample is exactly what kept it off the candidate list.
The scan surfaced its neighbour `regionOf` instead, and only following that to the class found it. Two
more went the same way later: writing `maxSessions()` and `suggestedName()` into the audit ledger's
triage table silently removed them from the next run, so *documenting a finding un-found it*.

A doc mention is evidence OF the defect, not against it. So docs are scored separately and reported:
a candidate the prose names is the "documented but unreachable" class this tool exists to catch, and
it is flagged `[documented]` rather than suppressed.

The audit ledger is excluded from that scoring, and the reason is the same bug one layer up. The
ledger is a record ABOUT this scan, not documentation of the system: naming a candidate while
triaging it says nothing about whether the product claims the method runs. Left in, it dominated —
the first corrected run flagged 9 candidates as documented and 7 of the 9 were flagged only by the
ledger's own triage table, so the headline number described this file rather than the product.

The output is deliberately a distribution first. A detector that fires on hundreds of methods is
reporting that this repository exposes API, not that it is full of dead code — the criterion-1 lesson.
"""
import os
import re
import sys
from collections import Counter, defaultdict

# The repository root, derived from this file's location (docs/design/tools/) rather than hard-coded:
# a tool pinned to one machine's checkout path is a tool only one machine can run.
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
SKIP = {"target", "node_modules", ".git", "dist", "installers", "generated-sources"}
CODE = (".java", ".ts", ".tsx", ".js", ".mjs")
# Config counts for reflective dispatch (a class or property named in plugin.xml IS wired), but not for calls.
CONFIG = (".xml", ".yml", ".yaml", ".json", ".properties")
DOCS = (".md",)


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


# String literals are kept (they carry reflective names); comments are blanked. A javadoc saying
# `{@code foo()}` or `{@link #foo()}` is describing the method, not calling it -- and those are everywhere,
# so counting them made this scan under-report across the whole tree. Strings are matched FIRST so that a
# `//` inside "http://..." is not mistaken for a line comment.
# Both quoted forms are bounded to one line, deliberately. Unbounded, a lone apostrophe in an English
# comment ("the client's own") opens a char-literal match that runs to the next apostrophe -- swallowing
# real code, declarations included. That is not hypothetical: it silently dropped JsRepositoryEndpoint
# .sequenceAsInt from the candidate list, and an A/B against the previous behaviour is what caught it.
COMMENT = re.compile(r"\"(?:\\.|[^\"\\\n])*\"|'(?:\\.|[^'\\\n])*'|/\*.*?\*/|//[^\n]*", re.S)


def code_only(t):
    return COMMENT.sub(lambda m: m.group(0) if m.group(0)[0] in "\"'" else " ", t)


def is_test(p):
    # The RCP tree is Tycho: its tests live in sibling BUNDLES named `*.tests/src/...`, not in a
    # `/src/test/` directory. Missing that counted 80-odd @Test methods as dead production API and put
    # 86 of 108 candidates in one module -- a big confident number about the wrong thing.
    return ("/src/test" in p or "/src/swt-test" in p or "-test/" in p
            or ".tests/" in p or "@Test" in read(p))


# ---- one pass: every name used as a call or a method reference, IN CODE ONLY -----------------------
calls = Counter()
refs = Counter()
for p in walk(CODE):
    t = code_only(read(p))
    calls.update(re.findall(r"\b(\w+)\s*\(", t))
    refs.update(re.findall(r"::\s*(\w+)", t))

# Reflective dispatch: a name a string literal mentions, in code or config. Not docs — prose quoting a
# method name is describing it, not wiring it.
literals = set()
for p in walk(CODE + CONFIG):
    literals.update(re.findall(r'"(\w+)"', code_only(read(p))))

# Docs are scored separately and reported, never subtracted: a candidate the prose names is the
# "documented but unreachable" class, the finding this tool exists to produce.
LEDGER = "design-note-audit-ledger.md"  # a record about the scan; see the module docstring
documented = set()
for p in walk(DOCS):
    if p.endswith(LEDGER):
        continue
    t = read(p)
    documented.update(re.findall(r"\b(\w+)\s*\(", t))
    documented.update(re.findall(r"`(\w+)`", t))

# ---- public method declarations in non-test Java ---------------------------------------------------
DECL = re.compile(
    r"(?P<ann>(?:@\w+(?:\([^)]*\))?\s+)*)"
    r"public\s+(?!class|interface|enum|record|@)(?:static\s+|final\s+|synchronized\s+|abstract\s+|default\s+)*"
    r"(?:<[^>]+>\s*)?(?P<type>[\w.<>,\[\]?\s]+?)\s+(?P<name>\w+)\s*\(", re.M)

def is_bodiless(t, open_paren):
    """True when the declaration at `open_paren` ends in `;` -- abstract, or an interface method."""
    depth, i = 0, open_paren
    while i < len(t):
        if t[i] == "(":
            depth += 1
        elif t[i] == ")":
            depth -= 1
            if depth == 0:
                rest = t[i + 1:i + 200].lstrip()
                # `throws X;` still counts as bodiless.
                rest = re.sub(r"^throws[\s\w.,]*", "", rest).lstrip()
                return rest.startswith(";")
        i += 1
    return False


LIFECYCLE = {"main", "run", "call", "close", "toString", "equals", "hashCode", "compareTo", "get", "accept",
             "apply", "test", "iterator", "start", "stop", "init", "destroy", "handle", "service"}

candidates = []
for p in walk((".java",)):
    if is_test(p):
        continue
    t = code_only(read(p))
    for m in DECL.finditer(t):
        name = m.group("name")
        if "@Override" in m.group("ann"):
            continue
        if name in LIFECYCLE or name in literals:
            continue
        if is_bodiless(t, m.end() - 1):
            continue
        # 1 == this declaration only.
        if calls[name] <= 1 and refs[name] == 0:
            candidates.append((os.path.relpath(p, ROOT), name, name in documented))

by_module = defaultdict(list)
for rel, name, in_docs in candidates:
    by_module[rel.split("/")[0]].append((rel, name, in_docs))

print("public methods in non-test Java with NO call site anywhere in the tree's CODE")
print("(no name(, no .name(, no ::name, in .java/.ts/.js/.mjs; docs are NOT call sites)\n")
print("total candidates: %d" % len(candidates))
print("  of which named in the docs: %d  <- the 'documented but unreachable' class"
      % sum(1 for _, _, d in candidates if d))
print("\nby module:")
for mod, rows in sorted(by_module.items(), key=lambda kv: -len(kv[1])):
    print("   %-38s %d" % (mod, len(rows)))

if "--list" in sys.argv:
    print("\n=== candidates  ([documented] = the prose names it, so the docs may be claiming it runs)")
    for rel, name, in_docs in sorted(candidates):
        print("   %-72s %-28s %s" % (rel, name, "[documented]" if in_docs else ""))
