"""Replay the falsification manifest: every recorded injection must still make its test fail, for its reason.

    replay-falsifications.py                 # every row (a full replay)
    replay-falsifications.py [id ...]        # just the named rows
    replay-falsifications.py --incremental   # skip rows proven green and untouched since (see below)

For each row: inject `replacement` in place of `anchor` in `file`, run `subject` in `module`, and require the
run to fail with `expect` present in its output. The file is restored whatever happens.

WHY THE OUTPUT IS CHECKED AND NOT JUST THE EXIT CODE. A test can fail for the wrong reason and look like it
worked -- a Tier-WC injection once tripped the production single-writer lock before reaching the clause it was
aimed at, and that red proved nothing. `expect` is the recorded failure signature, so a red that does not name
the injected defect is reported as WRONG-REASON: a third outcome, not a pass.

WHY A GREEN IS NOT REPORTED AS "the test stopped catching it". That is equally what a broken experiment looks
like (see the canary in falsify.sh). Here the same duty falls on FalsificationManifestTest, which proves on
every build that each anchor still resolves uniquely -- so "the injection did not apply" is already ruled out
by the time this runs, and a green really does mean the test no longer catches it.

WHY PYTHON AND NOT SHELL. The first cut was bash, and it misread the manifest: tab is IFS whitespace, so
`read -r` collapses a run of tabs into one delimiter and an EMPTY FIELD IS IMPOSSIBLE. The row whose
replacement is empty (a deletion) had every later column shifted left by one -- `expect` became the date --
and the run reported NO-RUN for a row that reproduces perfectly by hand. A silent misparse producing a wrong
verdict about a test: the failure class this whole manifest exists to record. `str.split("\t")` does not
collapse, so the trap is gone rather than worked around.

--------------------------------------------------------------------------------------------------------------
COST, AND THE TWO THINGS DONE ABOUT IT

A full replay is ~90 minutes and grows with every row, because the cost is dominated by Maven installs rather
than by the tests. Two changes, neither of which weakens a verdict:

1. ONE INSTALL PER ROW INSTEAD OF TWO. Each row used to install its module twice -- once carrying the
   injection, once to restore -- so 151 installing rows meant ~302 reactor builds. The restore-install exists
   so the next row does not run against an injected artifact, which is a real hazard: a stale installed jar
   once made a hand-run falsification look like it failed for the wrong reason, and the jar was the reason.
   But the restore is only needed when the NEXT row installs something else. Rows are grouped by install
   module and the restore is deferred to the end of each group, which collapses ~151 restore-installs into one
   per group. The deferral is tracked in `dirty` and flushed in a `finally`, including on Ctrl-C, because the
   whole point is that an injected artifact must never outlive the row that made it.

2. AN OPT-IN INCREMENTAL MODE. `--incremental` replays only rows that could have decayed: a row is skipped
   only if it was recorded green at some commit, its own manifest line is unchanged since, and NOTHING under
   its patched module, its install module or its test module has changed since -- committed or not. Changing
   this script replays everything, because an instrument that changed has to be re-read against the whole set
   (testing-the-apparatus.md 2.6).

   WHAT INCREMENTAL CANNOT SEE, stated because a cheaper check that quietly claims the expensive one's result
   is the exact failure this repository keeps finding. The module rule is coarse but it is not complete: a
   change in module A can break a row in module B without touching B, and this will skip that row. That is not
   hypothetical -- the full replay that prompted this work found a GREEN caused by a change to a test in a
   DIFFERENT module from the injection, which the module rule happens to catch and a narrower file rule would
   not have. So an incremental run REPORTS DIFFERENTLY and never records a full-replay marker: only a full run
   can license the checklist's "all reproducing", and the tool will say so rather than let the two blur.

Exit: 0 all replayed rows reproduced, 1 otherwise.
"""
import hashlib
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
MANIFEST = os.path.join(ROOT, "docs/design/falsification-manifest.tsv")
STATE = os.path.join(ROOT, "docs/design/replay-state.tsv")
SELF = os.path.relpath(os.path.abspath(__file__), ROOT)
FIELDS = ["id", "subject", "module", "install", "file", "anchor", "replacement", "expect", "verified"]
STATE_FIELDS = ["id", "commit", "row"]


def rows():
    out = []
    for n, line in enumerate(open(MANIFEST, encoding="utf-8"), 1):
        line = line.rstrip("\n")
        if not line.strip() or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) != len(FIELDS):
            raise SystemExit("manifest line %d has %d fields, expected %d" % (n, len(parts), len(FIELDS)))
        row = dict(zip(FIELDS, parts))
        row["raw"] = line
        for k in ("anchor", "replacement", "expect"):
            row[k] = row[k].replace("\\t", "\t").replace("\\n", "\n")
        out.append(row)
    return out


def mvn(args):
    return subprocess.run(["mvn"] + args, cwd=ROOT, capture_output=True, text=True)


def git(*args):
    return subprocess.run(["git"] + list(args), cwd=ROOT, capture_output=True, text=True)


# ---- incremental bookkeeping ---------------------------------------------------------------------------------

def row_fingerprint(row):
    """The row's own text. A row edited in any field is a different claim and must be replayed."""
    return hashlib.sha256(row["raw"].encode("utf-8")).hexdigest()[:16]


def read_state():
    if not os.path.exists(STATE):
        return {}
    state = {}
    for line in open(STATE, encoding="utf-8"):
        line = line.rstrip("\n")
        if not line.strip() or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) == len(STATE_FIELDS):
            state[parts[0]] = dict(zip(STATE_FIELDS, parts))
    return state


def write_state(state):
    with open(STATE, "w", encoding="utf-8") as out:
        out.write("# Replay state — the commit at which each manifest row was last observed to reproduce, and a\n"
                  "# fingerprint of the row's own text at that commit. Read by `replay-falsifications.py\n"
                  "# --incremental` to decide what it may skip; a cache, not a claim. Deleting it costs a full\n"
                  "# replay and nothing else. A row is skipped only when this file says it was green, its text is\n"
                  "# unchanged since, and nothing under its modules has moved — see the script's header for what\n"
                  "# that rule cannot see.\n"
                  "#\n"
                  "# id\tcommit\trow-fingerprint\n")
        for rid in sorted(state):
            entry = state[rid]
            out.write("%s\t%s\t%s\n" % (entry["id"], entry["commit"], entry["row"]))


def head_commit():
    out = git("rev-parse", "HEAD")
    return out.stdout.strip() if out.returncode == 0 else ""


def changed_paths_since(commit):
    """Every tracked path touched between `commit` and the working tree, or None when `commit` is unusable."""
    if not commit or git("cat-file", "-e", commit + "^{commit}").returncode != 0:
        return None
    paths = set()
    diff = git("diff", "--name-only", commit, "HEAD")
    if diff.returncode != 0:
        return None
    paths.update(p for p in diff.stdout.splitlines() if p)
    # Uncommitted work counts: a row whose module is edited but not yet committed is exactly as suspect.
    status = git("status", "--porcelain")
    for line in status.stdout.splitlines():
        path = line[3:].strip()
        if " -> " in path:                       # a rename reports both sides
            paths.update(part.strip() for part in path.split(" -> "))
        elif path:
            paths.add(path)
    return paths


def modules_of(row):
    """The modules a row's verdict can depend on: where it patches, what it installs, and where its test runs."""
    mods = {row["file"].split("/")[0], row["module"]}
    if row["install"] != "-":
        mods.add(row["install"])
    return {m for m in mods if m}


def skippable(row, state, changed):
    """Whether an incremental run may leave this row alone, and why not when it may not."""
    entry = state.get(row["id"])
    if entry is None:
        return False, "never recorded green"
    if entry["row"] != row_fingerprint(row):
        return False, "the manifest row changed since it was green"
    if changed is None:
        return False, "cannot diff against %s" % (entry["commit"][:12] or "an unknown commit")
    if any(p == SELF for p in changed):
        return False, "the replay script itself changed"
    for module in modules_of(row):
        if any(p == module or p.startswith(module + "/") for p in changed):
            return False, "%s changed" % module
    return True, "green at %s, nothing under %s touched since" % (
        entry["commit"][:12], "/".join(sorted(modules_of(row))))


# ---- the replay itself ---------------------------------------------------------------------------------------

def install(module):
    """Build and install `module` (and its dependencies) from whatever is on disk right now."""
    if module != "-":
        mvn(["-q", "-pl", module, "-am", "-DskipTests", "install"])


def replay(row):
    """Inject, run the one test, restore the source. The install is NOT restored here — see `dirty` in main."""
    path = os.path.join(ROOT, row["file"])
    original = open(path, encoding="utf-8").read()
    occurrences = original.count(row["anchor"])
    if occurrences != 1:
        return "STALE", "anchor occurs %d time(s) in %s" % (occurrences, row["file"])

    pmod = row["file"].split("/")[0]
    try:
        open(path, "w", encoding="utf-8").write(original.replace(row["anchor"], row["replacement"], 1))
        for d in (os.path.join(ROOT, pmod, "target/classes"),
                  os.path.join(ROOT, row["module"], "target/test-classes")):
            subprocess.run(["rm", "-rf", d])
        install(row["install"])
        run = mvn(["-pl", row["module"], "-Dtest=" + row["subject"],
                   "-Dsurefire.failIfNoSpecifiedTests=false", "test"])
    finally:
        open(path, "w", encoding="utf-8").write(original)
        # Drop the injected classes so the next build recompiles from the restored source. The matching install
        # is deferred to the group flush; until it happens the local repository still holds the injected jar,
        # which is why the flush is unconditional and runs even on an interrupt.
        subprocess.run(["rm", "-rf", os.path.join(ROOT, pmod, "target/classes")])

    log = run.stdout + run.stderr
    # "Tests run: 0" means the selector matched nothing. That is neither a pass nor a failure of the test --
    # it is the trap that made three falsifications prove nothing before this existed.
    if not re.search(r"Tests run: [1-9]", log):
        return "NO-RUN", "the selector '%s' matched no test" % row["subject"]
    if run.returncode == 0:
        return "GREEN", "the injection no longer makes %s fail" % row["subject"]
    if row["expect"] in log:
        return "ok", "red, naming the injected defect"
    return "WRONG-REASON", "it failed, but not with: %s" % row["expect"]


def grouped(selected):
    """Rows ordered so that consecutive rows share an install module, deterministically.

    Rows are independent -- each restores its own file -- so the order is free, and grouping is what lets the
    restore-install happen once per module instead of once per row. Groups keep their first-appearance order
    from the manifest so two runs of the same manifest print the same sequence.
    """
    order, groups = [], {}
    for row in selected:
        key = row["install"]
        if key not in groups:
            groups[key] = []
            order.append(key)
        groups[key].append(row)
    return [row for key in sorted(order, key=lambda k: (k != "-", order.index(k))) for row in groups[key]]


def main():
    args = sys.argv[1:]
    incremental = "--incremental" in args
    wanted = {a for a in args if not a.startswith("--")}
    unknown = {a for a in args if a.startswith("--")} - {"--incremental"}
    if unknown:
        raise SystemExit("unknown option: %s" % ", ".join(sorted(unknown)))

    all_rows = rows()
    missing = wanted - {r["id"] for r in all_rows}
    if missing:
        raise SystemExit("no such manifest id: %s" % ", ".join(sorted(missing)))
    selected = [r for r in all_rows if not wanted or r["id"] in wanted]

    state = read_state()
    skipped = []
    if incremental:
        # Rows go green at different commits, so each is diffed against its own baseline. The diffs are cached
        # per commit because most rows share a handful of them and `git diff` is the expensive part.
        diffs = {}
        keep = []
        for row in selected:
            entry = state.get(row["id"])
            base = entry["commit"] if entry else None
            if base not in diffs:
                diffs[base] = changed_paths_since(base)
            skip, why = skippable(row, state, diffs[base])
            (skipped if skip else keep).append((row, why))
        selected = [row for row, _ in keep]
        for row, why in keep:
            print("  %-26s %-13s %s" % (row["id"], "replay", why))

    head = head_commit()
    good, dirty = 0, None
    try:
        for row in grouped(selected):
            if dirty is not None and dirty != row["install"]:
                install(dirty)                    # flush the previous group before leaving its module
                dirty = None
            verdict, detail = replay(row)
            dirty = row["install"] if row["install"] != "-" else dirty
            print("  %-26s %-13s %s" % (row["id"], verdict, detail))
            good += verdict == "ok"
            if verdict == "ok" and head:
                state[row["id"]] = {"id": row["id"], "commit": head, "row": row_fingerprint(row)}
            else:
                state.pop(row["id"], None)
    finally:
        if dirty is not None:
            install(dirty)                        # never leave an injected artifact installed, even on Ctrl-C
        if head:
            write_state(state)

    # An incremental run that skipped nothing covered every row, so it IS a full replay and may say so. The
    # disclaimer belongs on a run that left something out -- claiming less than was done is its own inaccuracy,
    # and it would make --incremental unable to refresh the checklist even when it had earned the right to.
    if incremental and skipped:
        print("\n%d replayed, %d not reproducing, %d skipped — NOT a full replay (see the script header)"
              % (len(selected), len(selected) - good, len(skipped)))
    else:
        print("\n%d reproduced, %d not" % (good, len(selected) - good))
    return 0 if good == len(selected) else 1


if __name__ == "__main__":
    sys.exit(main())
