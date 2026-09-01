"""Replay the falsification manifest: every recorded injection must still make its test fail, for its reason.

    replay-falsifications.py [id ...]        # all rows, or just the named ones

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

Exit: 0 all requested rows reproduced, 1 otherwise.
"""
import os
import re
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
MANIFEST = os.path.join(ROOT, "docs/design/falsification-manifest.tsv")
FIELDS = ["id", "subject", "module", "install", "file", "anchor", "replacement", "expect", "verified"]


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
        for k in ("anchor", "replacement", "expect"):
            row[k] = row[k].replace("\\t", "\t").replace("\\n", "\n")
        out.append(row)
    return out


def mvn(args):
    return subprocess.run(["mvn"] + args, cwd=ROOT, capture_output=True, text=True)


def replay(row):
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
        if row["install"] != "-":
            mvn(["-q", "-pl", row["install"], "-am", "-DskipTests", "install"])
        run = mvn(["-pl", row["module"], "-Dtest=" + row["subject"],
                   "-Dsurefire.failIfNoSpecifiedTests=false", "test"])
    finally:
        open(path, "w", encoding="utf-8").write(original)
        subprocess.run(["rm", "-rf", os.path.join(ROOT, pmod, "target/classes")])
        if row["install"] != "-":
            mvn(["-q", "-pl", row["install"], "-am", "-DskipTests", "install"])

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


def main():
    wanted = set(sys.argv[1:])
    selected = [r for r in rows() if not wanted or r["id"] in wanted]
    unknown = wanted - {r["id"] for r in rows()}
    if unknown:
        raise SystemExit("no such manifest id: %s" % ", ".join(sorted(unknown)))

    good = 0
    for row in selected:
        verdict, detail = replay(row)
        print("  %-26s %-13s %s" % (row["id"], verdict, detail))
        good += verdict == "ok"
    print("\n%d reproduced, %d not" % (good, len(selected) - good))
    return 0 if good == len(selected) else 1


if __name__ == "__main__":
    sys.exit(main())
