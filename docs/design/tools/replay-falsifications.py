"""Replay the falsification manifest: every recorded injection must still make its test fail, for its reason.

    replay-falsifications.py                 # every row (a full replay)
    replay-falsifications.py [id ...]        # just the named rows
    replay-falsifications.py --incremental   # skip rows proven green and untouched since (see below)
    replay-falsifications.py --isolated ...  # in a private worktree and Maven repo; keep working meanwhile
    replay-falsifications.py --self-test     # check the skip rule; runs no build and no test
    replay-falsifications.py --anchors [path ...]  # which rows anchor these files (default: your changes)
    replay-falsifications.py --collect-coverage [subject ...]   # record what each subject loads (see 4)

For each row: inject `replacement` in place of `anchor` in `file`, run `subject` in `module`, and require the
run to fail with `expect` present in its output. The file is restored whatever happens.

WHY THE OUTPUT IS CHECKED AND NOT JUST THE EXIT CODE. A test can fail for the wrong reason and look like it
worked -- a the multi-process tier injection once tripped the production single-writer lock before reaching the clause it was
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
COST, AND THE FIVE THINGS DONE ABOUT IT

A full replay is ~48 minutes over 191 rows — 15.1 s a row, and the cost is dominated by Maven rather than by the
tests. It grows with every row, and the manifest grew from 107 to 191 rows in two days, so the arithmetic is the
problem: a day's work adds ~10 minutes to every later full replay.

DURATION IS NOT THE WORST OF IT. A replay edits files in the tree and installs the injected artifact into the
local Maven repository for the length of each row, so it does not merely occupy the machine — it makes the
checkout and ~/.m2 untrustworthy while it runs. A developer could not build alongside it, which turned a
48-minute audit into 48 minutes of stopped work. Five changes, none of which weakens a verdict:

0. THE WIPE IS KEYED ON THE INJECTED FILE, NOT ON TWO MODULES. Every row discarded two build-output trees
   before its run: the patched module's `target/classes` and the TEST module's `target/test-classes`. The
   second is what cost, and 319 of 347 rows paid it for nothing.

   IT WAS MEASURED BEFORE IT WAS CHANGED, because "Maven dominates" is a claim about which Maven. Timing the
   two phases a row runs, three iterations each on the manifest's biggest triple (an injection in
   repository-server, a subject in repository-integration-tests):

       install phase   10.68 / 11.05 / 11.14 s        -- with -am
       test phase      12.43 / 12.07 / 12.47 s        -- test-classes wiped, as the old rule left them
       test phase       4.96 / 5.03 s                 -- test-classes kept

   So the wipe was 7.8 s of a 12.5 s test phase, and `-am` — the other suspect, and the one this note would
   have guessed — costs NOTHING: 10.94 vs 10.91 s without it, because Maven's incremental build makes the
   upstream modules no-ops. The model predicts 220*(11.0+12.3) + 127*11.0 = 6,514 s against the 6,272 s the
   full replay of 2026-09-16 actually took, which is close enough to say the two phases are the whole cost.

   WHAT IT WAS WORTH, AND THE INSTRUMENT THAT NEARLY SAID OTHERWISE. The obvious check is two full replays:
   6,272 s before, 5,209 s after, 18.07 to 15.01 s a row. That is a 17% cut where the phase timings predict
   about 40%, and the gap is not the change underperforming -- it is the measurement. The two runs are hours
   apart, and CLAUDE.md's rule is that absolutes across runs are not comparable; the reference benchmark
   co-measured with each showed a spread wide enough to hold the whole discrepancy. Twenty rows of the
   targeted population, replayed under both rules BACK TO BACK on one machine, settle it: 24.25 s/row under
   the old rule, 16.55 under the new, a saving of 7.70 s -- the 7.8 s the phase timings named. The full-replay
   figure is what the budget must be set against; it is not what the change should be attributed from.

   WHY DROPPING IT DOES NOT WEAKEN A VERDICT. The replay changes one file. If that file is production code,
   the test module's test sources are byte-identical and the JVM binds them to the installed artifact by name
   at run time, so there is nothing the replay could have made stale. The hazard is the other direction — an
   injected class outliving its row — and that is answered where it arises: the row that injects wipes its own
   output tree afterwards as well as before, so a later row never has to clear up after a predecessor it
   cannot see. Relying instead on maven-compiler-plugin noticing a newer source would be a staleness heuristic
   standing in for a guarantee, which is the substitution this manifest exists to catch.

   IT ALSO FIXES TWO THINGS THE MODULE RULE HAD WRONG. A row injecting into a test source wiped the tree of
   the module its SUBJECT runs in, which for `rebase-loops-wait-headof` is not the module the injected file
   lives in — so that row's injected class reached its run only by the heuristic just named. And eleven rows
   whose injection is a markdown file, a workflow or a pom were rebuilding a test tree to change a sentence.

1. ONE INSTALL PER ROW INSTEAD OF TWO. Each row used to install its module twice -- once carrying the
   injection, once to restore -- so 151 installing rows meant ~302 reactor builds. The restore-install exists
   so the next row does not run against an injected artifact, which is a real hazard: a stale installed jar
   once made a hand-run falsification look like it failed for the wrong reason, and the jar was the reason.
   But the restore is only needed when the NEXT row installs something else. Rows are grouped by install
   module and the restore is deferred to the end of each group, which collapses ~151 restore-installs into one
   per group. The deferral is tracked in `dirty` and flushed in a `finally`, including on Ctrl-C, because the
   whole point is that an injected artifact must never outlive the row that made it.

2. AN OPT-IN INCREMENTAL MODE. `--incremental` replays only rows that could have decayed: a row is skipped
   only if it was recorded green at some commit, its own manifest line is unchanged since, and nothing it
   depends on has moved since -- committed or not. Changing this script replays everything, because an
   instrument that changed has to be re-read against the whole set (testing-the-apparatus.md 2.6).

   WHAT "DEPENDS ON" MEANS, AND WHY IT IS NOT THE TEST MODULE. The first cut treated all three of a row's
   modules as lumps: patched, installed, and the one its test runs in. That third one made the mode nearly
   useless, and the reason is the manifest's shape rather than the rule's logic. 143 of 186 rows run their
   subject in repository-integration-tests, so a single new test file there invalidated three quarters of the
   ledger: the first run after such a commit replayed 183 of 186 and skipped 3. A row about a residency guard
   in repository-server was replayed because a notifier conformance test had been added three modules away.

   The patched and install modules stay coarse -- an injection travels through its own module's production
   code and the test runs against the installed artifact, so anything moving inside either can change a
   verdict silently. The TEST module is narrowed: a changed .java under its src/test is ignored unless it is
   the subject itself or the subject names it. Everything else under that module still invalidates, because a
   pom, a resource or a META-INF/services entry can reach a row without being named.

   It is not only a narrowing. A changed class the subject NAMES now invalidates wherever it lives, which the
   module rule could not do at all: a row whose subject extends a contract in repository-clientkit-testkit
   never listed that module, so a change to the contract was invisible.

   ON THE GREEN THIS RULE IS OFTEN SAID TO MISS. An earlier version of this note claimed the full replay's one
   GREEN -- clientkit-validator-join, where a rewired test stopped reaching the helper the row injected into --
   was caught by the module rule and would be missed by a narrower one. That is wrong, and checking it is
   cheap: the rewired file was RubricPreCommitGateOverHttpTest.java (commit 6fad980), which is that row's own
   SUBJECT. Keying on the subject's source catches it directly. The claim was written from memory rather than
   from the commit, which is the habit this manifest exists to break.

   WHAT IT STILL CANNOT SEE, stated because a cheaper check that quietly claims the expensive one's result is
   the exact failure this repository keeps finding: one hop, by name. A subject reaching a changed class only
   through a helper it names is skipped, and so is a dependency carried by something other than a name. So an
   incremental run REPORTS DIFFERENTLY and never records a full-replay marker: only a full run can license the
   checklist's "all reproducing", and the tool will say so rather than let the two blur.

   WHAT INVALIDATES THE LEDGER IS NOW HALF THIS SCRIPT, NOT ALL OF IT. §2.6 -- an instrument that changed must be
   re-read against the whole set -- was applied to the file, so any edit here replayed every row. Three of the
   most expensive runs on record were exactly that, twice for changes that could not have altered a verdict. The
   rule conflates two instruments: the VERDICT ENGINE decides what a recorded "ok" meant, and changing it does
   invalidate everything; the SKIP RULE only decides what to look at next, and a row observed red at commit X
   stays a fact about commit X however the tool later chooses what to re-check. See the lists below the imports;
   `--self-test` fails if a function is in neither or both.

3. AN ISOLATED MODE. `--isolated` runs the whole thing in a detached git worktree against a private Maven
   repository, so the developer's checkout and ~/.m2 are untouched and work continues alongside. The worktree is
   kept between runs for its build output; the repository is seeded once by hard-linking the shared one (25 MB of
   real extra disk out of 491 MB) with the project's own group copied for real, because an install replaces a
   file and through a hard link that would write into the shared repository. Uncommitted tracked changes are
   carried in; untracked files are not.

4. COVERAGE-KEYED INVALIDATION. The scopes above are whole modules, and repository-server is very coarse: a
   change to one class there invalidated 90 rows, most of whose subjects never execute it.
   `--collect-coverage` runs each subject under `-Xlog:class+load` and records the project classes it loads; a
   changed production class inside a scope is then dismissed when the subject never loaded it. Collecting all
   66 subjects takes about five minutes and produces ~200 KB.

   CLASS GRANULARITY, NOT PACKAGE, and the difference is the whole point: HessianPortEdgeControlsTest -- the
   biggest row-carrier at 13 rows -- loads eight classes in server.persistence and NOT VellumSchema, and three
   in server.crypto and NOT JdbcEscrowVault. A package rule would have invalidated all thirteen.

   WHAT IT IS WORTH, measured over five real commits rather than argued: 251 rows down to 197, 63 minutes to
   50. The spread is what matters. A commit touching leaf classes gains a great deal (the escrow vault: 90 rows
   to 52); one touching ServerLauncher or RepositoryService gains almost nothing (the tag store: 131 to 125),
   because nearly every subject that boots a node really does load those. That is a true dependency, not a
   weakness in the rule, and no amount of finer keying short of per-method execution would change it.

   IT FAILS CLOSED FOUR WAYS. A subject with no record uses the module rule. A subject whose own source moved
   since its record uses the module rule, because it may load a different set now. A changed file that did not
   exist when the record was taken is never dismissed. And anything that is not a production .java -- a pom, a
   resource, a services entry -- is never dismissed, because a row can depend on those without loading a class.
   Collection itself fails closed too: a subject is only recorded if surefire reported tests run AND the
   subject's own class appears in the load log, since a run that did not happen would otherwise be recorded as
   depending on nothing and skip its rows forever.

   `--self-test` exercises the skip rule against table-driven cases and runs nothing else.

Exit: 0 all replayed rows reproduced, 1 otherwise.
"""
import hashlib
import inspect
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
MANIFEST = os.path.join(ROOT, "docs/design/falsification-manifest.tsv")
STATE = os.path.join(ROOT, "docs/design/replay-state.tsv")
COVERAGE = os.path.join(ROOT, "docs/design/replay-coverage.tsv")
FIELDS = ["id", "subject", "module", "install", "file", "anchor", "replacement", "expect", "verified"]
STATE_FIELDS = ["id", "commit", "row"]

# Every project class name starts with this, so it is elided in the coverage file and put back on read.
CLASS_PREFIX = "com.humanfactor.emf."

# ---- which half of this script invalidates the ledger ---------------------------------------------------------
#
# testing-the-apparatus.md §2.6 says an instrument that changed has to be re-read against the whole set. That is
# right, and it was applied to the whole file: ANY edit here replayed every row, including an edit to a print
# statement. Three of this manifest's most expensive runs were that — 191 rows, ~49 minutes each, twice for a
# change that could not have altered a single verdict.
#
# The rule conflates two instruments with different standing.
#
# The VERDICT ENGINE decides what a recorded "ok" MEANT: how a row is parsed, how the injection is applied and
# restored, what is installed, how the test is run, how its output is judged, and what gets written down. Change
# any of that and every stored verdict is a claim made by a machine that no longer exists. It invalidates the
# whole ledger, and must.
#
# The SKIP RULE only decides what to LOOK AT next time. A row observed red-for-its-stated-reason at commit X is a
# fact about commit X however the tool later chooses what to re-check. Changing it cannot make a past observation
# wrong — it can only make a future skip wrong, which is the new rule's problem and not the ledger's. So it
# invalidates nothing, and the skip-rule rewrite that would have cost 49 minutes now costs zero.
#
# Everything else — the header, the CLI, the self-test, the isolation wrapper, the reporting — is neither.
#
# Membership is checked, not trusted: `--self-test` fails if a module-level function is in none of these lists or
# in more than one, so adding a function forces the classification rather than defaulting to "harmless".
VERDICT_ENGINE = ["rows", "row_fingerprint", "mvn", "git", "tool", "remove_tree", "head_commit", "read_state",
                  "install", "injected_output", "replay", "restore", "grouped", "run"]
SKIP_RULE = ["changed_paths_since", "patched_modules", "subject_source", "names_referenced_by",
             "invalidating_change", "skippable", "read_coverage", "class_of", "existed_at", "coverage_for"]
NOT_AN_INSTRUMENT = ["write_state", "engine_fingerprint", "module_functions", "classification_is_complete",
                     "isolated", "link_tree", "collect_coverage", "coverage_cases", "anchors", "historical_case",
                     "restore_preserves_timestamps", "self_test", "main"]


def engine_fingerprint():
    """A hash of the verdict engine's source — what the ledger's stored verdicts were produced by."""
    source = "".join(inspect.getsource(globals()[name]) for name in sorted(VERDICT_ENGINE))
    return hashlib.sha256(source.encode("utf-8")).hexdigest()[:16]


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


def tool(name):
    """The absolute path to an external tool, resolved the way the platform spells it.

    `subprocess.run(["mvn", ...])` works on Unix and does not on Windows, where Maven is `mvn.cmd`: the exec
    family does not consult PATHEXT, so the bare name is simply not found. `shutil.which` does consult it, and
    returns the full path, which also removes any ambiguity about which Maven a shell alias might have picked.

    Failing loudly here rather than at the first call site is deliberate. A missing Maven surfaced through a
    subprocess error is a stack trace about a file not found; this says which tool and that a replay needs it.
    """
    found = shutil.which(name)
    if found is None:
        raise SystemExit("cannot find '%s' on PATH — a replay drives both Maven and git, and needs both" % name)
    return found


def mvn(args):
    """Maven, into an isolated local repository when one is set — see `isolated`.

    An install carrying an injection goes into the local repository for the length of the row, so a build started
    anywhere else on the machine can resolve a poisoned artifact. That is not hypothetical: this script's own
    header records a hand-run falsification that failed for the wrong reason because of a stale installed jar.
    Pointing the run at its own repository is what makes it safe to work while a replay is in flight.
    """
    repo = os.environ.get("VELLUM_REPLAY_M2")
    prefix = ["-Dmaven.repo.local=" + repo] if repo else []
    return subprocess.run([tool("mvn")] + prefix + args, cwd=ROOT, capture_output=True, text=True)


def git(*args):
    return subprocess.run([tool("git")] + list(args), cwd=ROOT, capture_output=True, text=True)


def link_tree(source, destination):
    """Mirror a directory tree using hard links, falling back to real copies where they cannot be made.

    This was `cp -al`, which Windows has no equivalent of. The links are the whole point — a Maven repository is
    gigabytes, and the seeding has to cost neither the time nor the disk of a real copy — so the fallback is
    per-file rather than whole-tree: os.link works on NTFS, but not across volumes, and a scratch directory on a
    different drive from ~/.m2 is an ordinary Windows arrangement rather than an exotic one. Falling back file by
    file means such a setup is slower to seed and still correct, instead of failing outright.

    Safety here is the same as it was: nothing WRITES through these links. Maven publishes an artifact by
    replacing the file, which breaks the link rather than following it, and the project's own group is copied for
    real by the caller precisely because that is the group a replay does replace.

    TOPS UP AN EXISTING TREE rather than requiring an empty one, because the seeding used to happen exactly once
    and the repository is offline. Add a third-party dependency the tree had never needed — a build plugin, say —
    and every later isolated replay failed on "Cannot access central … in offline mode", naming an artifact that
    has nothing to do with the injection. A verdict of "not reproduced" that is really "the cache predates your
    change" is the worst kind this tool can give: it looks like a finding.
    """
    def link_or_copy(src, dst):
        if os.path.exists(dst):
            # Already seeded. Checked rather than attempted, because on a top-up the destination is a hard link
            # to this very file: os.link then raises FileExistsError, and the copy2 fallback raises "are the same
            # file", so an untested top-up fails on every artifact it has already got right.
            return
        try:
            os.link(src, dst)
        except (OSError, NotImplementedError, AttributeError):
            shutil.copy2(src, dst)

    shutil.copytree(source, destination, copy_function=link_or_copy, symlinks=True,
                    dirs_exist_ok=True, ignore_dangling_symlinks=True)


def remove_tree(path):
    """Delete a directory tree, or do nothing if it is not there.

    This was `subprocess.run(["rm", "-rf", path])`, which is not a command Windows has. Silence made it worse
    than a plain break: `rm` missing is a non-zero exit that nothing checked, so the deletion simply did not
    happen and the replay carried on against build output it believed it had cleared — a row would then be
    checked against stale classes, which is the one failure mode this tool exists to be trustworthy about.
    """
    shutil.rmtree(path, ignore_errors=True)


# ---- incremental bookkeeping ---------------------------------------------------------------------------------

def row_fingerprint(row):
    """The row's own text. A row edited in any field is a different claim and must be replayed."""
    return hashlib.sha256(row["raw"].encode("utf-8")).hexdigest()[:16]


def read_state():
    """The ledger, or nothing when it was written by a different verdict engine.

    The engine line is checked here rather than left to a caller because it is the one place the ledger's whole
    validity is decided: verdicts recorded by a machine this file no longer describes are not evidence about
    anything. A file with no engine line — written before the check existed — is discarded for the same reason.
    """
    if not os.path.exists(STATE):
        return {}
    state = {}
    engine = None
    for line in open(STATE, encoding="utf-8"):
        line = line.rstrip("\n")
        if line.startswith("#engine\t"):
            engine = line.split("\t", 1)[1].strip()
            continue
        if not line.strip() or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) == len(STATE_FIELDS):
            state[parts[0]] = dict(zip(STATE_FIELDS, parts))
    if engine != engine_fingerprint():
        print("  the ledger was written by a different verdict engine (%s, now %s) — replaying everything"
              % (engine or "none recorded", engine_fingerprint()))
        return {}
    return state


def write_state(state):
    # newline="\n" for the same reason the subjects are restored that way: this file is COMMITTED, and
    # .gitattributes pins the tree to LF. Text mode on Windows would write CRLF, so a replay would leave two
    # ledgers modified in every line and the tree dirty against its own rule, having changed nothing.
    with open(STATE, "w", encoding="utf-8", newline="\n") as out:
        out.write("# Replay state — the commit at which each manifest row was last observed to reproduce, and a\n"
                  "# fingerprint of the row's own text at that commit. Read by `replay-falsifications.py\n"
                  "# --incremental` to decide what it may skip; a cache, not a claim. Deleting it costs a full\n"
                  "# replay and nothing else. A row is skipped only when this file says it was green, its text is\n"
                  "# unchanged since, and nothing it depends on has moved — its patched and install modules whole,\n"
                  "# its test module minus the sibling test files it never names. See the script's header for what\n"
                  "# that rule cannot see.\n"
                  "#\n"
                  "# The engine line is the hash of the verdict engine that produced these observations. A run\n"
                  "# whose engine differs discards the whole file: those verdicts were made by a machine the\n"
                  "# script no longer describes. A change to the SKIP rule does not appear here and does not\n"
                  "# invalidate anything, because it cannot make a past observation wrong.\n"
                  "#\n"
                  "#engine\t" + engine_fingerprint() + "\n"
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


def patched_modules(row):
    """The scopes a row's verdict depends on: where it patches, what it installs, and where its test runs.

    A scope is a Maven module directory, so anything moving inside it counts — production code the injection
    travels through, the pom that builds it, a resource the test loads. Where the patched path is NOT in a
    module (`docs/…`, `.github/…`) the scope is the patched FILE, because there is no build unit to speak of
    and treating the whole of `docs` as one would let an unrelated design note invalidate the row.
    """
    scopes = set()
    top = row["file"].split("/")[0]
    scopes.add(top if os.path.exists(os.path.join(ROOT, top, "pom.xml")) else row["file"])
    if row["install"] != "-":
        scopes.add(row["install"])
    scopes.add(row["module"])
    return {s for s in scopes if s}


_subject_sources = {}


def subject_source(row):
    """The test source file of the row's subject class, repo-relative, or None when it cannot be located.

    None is not "no dependency" — it is "the rule cannot see", and callers must fail closed on it.
    """
    cls = row["subject"].split("#")[0]
    module = row["module"]
    key = (module, cls)
    if key not in _subject_sources:
        found = None
        for base, _, files in os.walk(os.path.join(ROOT, module, "src", "test")):
            if cls + ".java" in files:
                found = os.path.relpath(os.path.join(base, cls + ".java"), ROOT).replace(os.sep, "/")
                break
        _subject_sources[key] = found
    return _subject_sources[key]


def names_referenced_by(path):
    """Simple identifiers appearing in `path` — used to ask whether the subject names a changed class."""
    try:
        return set(re.findall(r"\b[A-Z]\w*\b", open(os.path.join(ROOT, path), encoding="utf-8").read()))
    except OSError:
        return set()


def read_coverage():
    """`subject class -> (commit, {loaded project classes})`, for the subjects that have been collected."""
    coverage = {}
    if not os.path.exists(COVERAGE):
        return coverage
    for line in open(COVERAGE, encoding="utf-8"):
        line = line.rstrip("\n")
        if not line.strip() or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) == 3:
            coverage[parts[0]] = (parts[1], {CLASS_PREFIX + c for c in parts[2].split(",") if c})
    return coverage


def class_of(path):
    """The class a production source path declares, or None when the path is not one."""
    marker = "/src/main/java/"
    if not path.endswith(".java") or marker not in path:
        return None
    return path.split(marker, 1)[1][:-len(".java")].replace("/", ".")


def existed_at(commit, path):
    return git("cat-file", "-e", "%s:%s" % (commit, path)).returncode == 0


def coverage_for(row, coverage, changed_since):
    """The classes this row's subject loads, or None when that record cannot be trusted for this decision.

    Trusted means: collected, and collected against a subject that has not moved since. A subject whose source
    changed may load an entirely different set now, and a stale set is worse than none — it would dismiss a
    changed class the test has started calling.
    """
    entry = coverage.get(row["subject"].split("#")[0])
    if entry is None:
        return None
    commit, classes = entry
    subject = subject_source(row)
    moved = changed_since(commit)
    if moved is None or subject is None or subject in moved:
        return None
    return classes


def invalidating_change(row, changed, coverage=None, changed_since=None):
    """The change that means this row must be replayed, or None when nothing it depends on has moved.

    A SIBLING TEST IS NOT A DEPENDENCY, and that is the whole of this rule. Exactly one test runs per row — the
    subject — so another test class sitting in the same module cannot change the verdict. It is compiled by the
    install and nothing more. Yet 143 of the manifest's rows run their subject in repository-integration-tests
    and 50 more install it, so under a whole-module rule a single new test file there invalidated nearly the
    whole ledger: the first run after such a commit replayed 183 of 186 and skipped 3. A row about a residency
    guard in repository-server was replayed because a notifier conformance test had been added three modules
    away, which is not a dependency by any reading.

    So within every scope the row depends on, a changed `.java` under `src/test/` is ignored unless it is the
    subject itself or the subject names it. Everything else in those scopes still invalidates — production
    sources, poms, resources, a META-INF/services entry — because a row can depend on any of those without
    naming them.

    IT IS NOT ONLY A NARROWING. A changed class the subject names invalidates WHEREVER IT LIVES, which the
    module rule could not express at all: a row whose subject extends a contract in repository-clientkit-testkit
    never listed that module among its three, so a change to the contract was invisible to the old rule.

    PRODUCTION CODE IS NARROWED BY WHAT THE SUBJECT ACTUALLY LOADS, where that has been measured. The scopes
    above are still whole modules, and for a module like repository-server that is very coarse: a change to one
    class there invalidated 90 rows, most of whose subjects never execute it. `--collect-coverage` records the
    project classes each subject loads, and a changed production class inside a scope is then dismissed when the
    subject never loaded it. Measured on the commit that motivated this: HessianPortEdgeControlsTest, the single
    biggest row-carrier at 13 rows, loads 193 project classes and neither of the two that commit changed — so
    all 13 of its rows were replayed for nothing.

    Class granularity, not package: that same subject loads eight classes in server.persistence and not
    VellumSchema, and three in server.crypto and not JdbcEscrowVault. A package rule would have invalidated
    every one of those rows, which is the case the whole exercise is about.

    IT IS PARTIAL AND FAILS CLOSED, in four ways. A subject with no record uses the module rule. A subject whose
    own source has moved since its record was taken uses the module rule, because it may load a different set
    now. A changed file that did not exist when the record was taken cannot have been loaded, so it is never
    dismissed. And anything that is not a production .java — a pom, a resource, a META-INF/services entry — is
    never dismissed either, because a row can depend on those without loading a class from them.

    WHAT IT STILL CANNOT SEE. One hop, by name, for test-side changes. A subject that reaches a changed test
    class only through a helper it names — two hops — is skipped. And class loading is not execution: a class
    loaded but never called still counts as a dependency here, which is the safe direction.
    """
    coverage = coverage if coverage is not None else {}
    changed_since = changed_since or (lambda commit: changed_paths_since(commit))
    subject = subject_source(row)
    if subject is None:
        return "cannot locate the source of %s under %s/src/test" % (
            row["subject"].split("#")[0], row["module"])
    if subject in changed:
        return "its own subject changed (%s)" % subject

    named = names_referenced_by(subject)
    for path in sorted(changed):
        if path.endswith(".java") and path.rsplit("/", 1)[-1][:-len(".java")] in named:
            return "%s changed and the subject names it" % path

    loaded = coverage_for(row, coverage, changed_since)
    record = coverage.get(row["subject"].split("#")[0])
    for scope in sorted(patched_modules(row)):
        for path in sorted(changed):
            if path != scope and not path.startswith(scope + "/"):
                continue
            if path.endswith(".java") and "/src/test/" in path:
                continue                      # a sibling test: compiled, never run, cannot move this verdict
            if loaded is not None:
                cls = class_of(path)
                if cls is not None and cls not in loaded and existed_at(record[0], path):
                    continue                  # the subject has never loaded this class
            return "%s changed (%s)" % (scope, path)
    return None


def skippable(row, state, changed, coverage=None, changed_since=None):
    """Whether an incremental run may leave this row alone, and why not when it may not."""
    entry = state.get(row["id"])
    if entry is None:
        return False, "never recorded green"
    if entry["row"] != row_fingerprint(row):
        return False, "the manifest row changed since it was green"
    if changed is None:
        return False, "cannot diff against %s" % (entry["commit"][:12] or "an unknown commit")
    reason = invalidating_change(row, changed, coverage, changed_since)
    if reason is not None:
        return False, reason
    return True, "green at %s, nothing it depends on touched since" % entry["commit"][:12]


# ---- the replay itself ---------------------------------------------------------------------------------------

def install(module):
    """Build and install `module` (and its dependencies) from whatever is on disk right now."""
    if module != "-":
        mvn(["-q", "-pl", module, "-am", "-DskipTests", "install"])


def injected_output(rel):
    """The one build-output tree the injected file compiles into, or None when it compiles into none.

    This replaces a pair of wipes chosen by MODULE — the patched module's `target/classes` and the test module's
    `target/test-classes` — with the single tree the injected source actually produces. The two rules agree on
    the common case and differ in three ways that matter:

    * A row injecting into production code no longer discards the test module's compiled tests. Nothing the
      replay did could have made them stale: the test sources are byte-identical, and the JVM binds them to the
      installed artifact by name at run time. Measured, that wipe was 7.8 s of a 12.5 s test phase and 319 of
      347 rows paid it for nothing.
    * A row injecting into a TEST source now wipes that source's OWN module's test tree. The module rule wiped
      the tree of the module the SUBJECT runs in, which is a different module for `rebase-loops-wait-headof` —
      so that row's injected class reached its run only because maven-compiler-plugin noticed a newer source,
      which is a staleness heuristic and not a guarantee.
    * A row injecting into something that is not compiled at all — a markdown file, a workflow, a pom — wipes
      nothing. Eleven rows were rebuilding a test tree to change a sentence in `docs/deployment.md`.

    Returns a repository-relative path, or None. A path under neither src tree (a Tycho module laid out as
    `repository-rcp/<bundle>/src/...`, a doc, a pom) has no output tree here and yields None.
    """
    for marker, out in (("/src/test/", "test-classes"), ("/src/main/", "classes")):
        if marker in rel:
            return os.path.join(rel.split(marker)[0], "target", out)
    return None


def restore(path, original, stamps):
    """Put a subject back exactly as it was found — contents and timestamps both.

    Write with newline="\\n" so the restore cannot rewrite the file to the platform's endings: without it, a
    replay on Windows would restore every subject it touched as CRLF, leaving the tree dirty against
    .gitattributes' `text=auto eol=lf` and reporting no failure while doing it.

    The timestamps matter for a reason outside this tool. Three freshness guards — the transpiled engine bundle,
    the installed jar the RCP bundles resolve, and repository-dist — decide by comparing a source's mtime against
    a build product, and a restored file is byte-identical to the one they were built from. Bumping its mtime is
    a claim that something changed when nothing did, and it costs a full rebuild of all three.
    """
    open(path, "w", encoding="utf-8", newline="\n").write(original)
    os.utime(path, (stamps.st_atime, stamps.st_mtime))


def restore_preserves_timestamps():
    """{@code restore} really puts both halves back — checked, because half of it is invisible.

    A regression here is silent in the worst way: the replay still passes, the tree is still clean, and the
    damage lands on a later sweep as two dozen freshness refusals naming a file nobody edited. The tempting
    response to that is the one flag this repository forbids, so the guard is cheaper than the failure.
    """
    with tempfile.TemporaryDirectory() as tmp:
        path = os.path.join(tmp, "Subject.java")
        open(path, "w", encoding="utf-8", newline="\n").write("original\n")
        yesterday = time.time() - 86400
        os.utime(path, (yesterday, yesterday))
        stamps = os.stat(path)

        open(path, "w", encoding="utf-8", newline="\n").write("injected\n")
        assert os.stat(path).st_mtime != stamps.st_mtime, "the fixture did not move the mtime"
        restore(path, "original\n", stamps)

        failures = 0
        for label, ok in (("restore puts the contents back",
                           open(path, encoding="utf-8").read() == "original\n"),
                          ("restore puts the mtime back",
                           os.stat(path).st_mtime == stamps.st_mtime)):
            failures += not ok
            print("  %-42s %-8s %s" % (label, "ok" if ok else "WRONG", "" if ok else "the guards will refuse"))
        return failures


def replay(row):
    """Inject, run the one test, restore the source. The install is NOT restored here — see `dirty` in main."""
    path = os.path.join(ROOT, row["file"])
    # Read in text mode (universal newlines, so a CRLF checkout collapses to \n before the anchor is matched) and
    # write back with newline="\n" so the restore cannot rewrite the file to the platform's endings. Without the
    # explicit newline, a replay on Windows would restore every subject it touched as CRLF -- leaving the tree
    # dirty against .gitattributes' `text=auto eol=lf`, and reporting no failure while doing it.
    original = open(path, encoding="utf-8").read()
    occurrences = original.count(row["anchor"])
    if occurrences != 1:
        return "STALE", "anchor occurs %d time(s) in %s" % (occurrences, row["file"])

    # The subject's timestamps, put back with its contents below. A replay ends with the file byte-identical to
    # how it started, so a bumped mtime is a claim that something changed when nothing did -- and three freshness
    # guards read exactly that claim. One replay of a repository-client row left the transpiled engine bundle, the
    # installed jar the RCP bundles resolve, and repository-dist all refusing a sweep over an unmodified tree:
    # 23 of 50 tiers, every one of them naming the file this tool had restored.
    #
    # Restoring the timestamp is safe in the direction that matters. A crash that never reaches the restore leaves
    # the injected text with a NEW mtime, so the guards still refuse -- the failure mode preserved here is the one
    # that over-refuses, never the one that runs a harness against code the tree does not contain.
    stamps = os.stat(path)

    stale = injected_output(row["file"])
    try:
        open(path, "w", encoding="utf-8", newline="\n").write(
            original.replace(row["anchor"], row["replacement"], 1))
        # Before: so the build compiles the INJECTED source rather than reusing output from the restored one.
        if stale is not None:
            remove_tree(os.path.join(ROOT, stale))
        install(row["install"])
        run = mvn(["-pl", row["module"], "-Dtest=" + row["subject"],
                   "-Dsurefire.failIfNoSpecifiedTests=false", "test"])
    finally:
        # Contents and timestamps both; see restore(). An exception inside it leaves the new mtime to refuse the
        # freshness guards, which is the right way round -- the preserved failure mode over-refuses, and never
        # runs a harness against code the tree does not contain.
        restore(path, original, stamps)
        # After: the same tree again, so no injected class outlives the row that made it. This is the half that
        # lets every OTHER row skip the wipe — the guarantee is made by the row that injected, not by each later
        # row clearing up after a predecessor it cannot see. The matching install is deferred to the group flush;
        # until it happens the local repository still holds the injected jar, which is why the flush is
        # unconditional and runs even on an interrupt.
        if stale is not None:
            remove_tree(os.path.join(ROOT, stale))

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


def run(selected, state):
    """Replay each row, updating `state`, and return how many reproduced.

    The install deferral and its `finally` flush live here rather than in `main` because they are what makes a
    verdict mean anything: an injected artifact left installed would make the NEXT row's red belong to the
    previous row's defect. That is why this is verdict-engine code and the CLI around it is not.
    """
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
    return good


def anchors(paths):
    """Report which manifest rows anchor into `paths`, and whether each anchor still resolves.

    THE PROBLEM THIS SOLVES IS TIMING, NOT COVERAGE. FalsificationManifestTest already proves every anchor still
    occurs exactly once, on every build. But an anchor is INVISIBLE WHILE YOU ARE EDITING THE LINE IT POINTS AT:
    nothing in the file says a row depends on it, so the first news is a red build in a module you were not
    working in, minutes later, naming a row you had never heard of. That happened three times in one afternoon —
    a request-body cap, a verification-map count, and that count's `expect` string, each broken by an edit that
    was correct on its own terms.

    So this answers the question at the moment it is cheap to ask: before touching a file, what claims does it
    carry? With no paths it reports on everything currently modified, which is the pre-commit case. It runs no
    build and no test, and it is the same anchor arithmetic the build does — one place, two callers.

    Exits non-zero when an anchor in one of those files no longer resolves, so it can be a hook as well as a
    question.
    """
    if not paths:
        status = git("status", "--porcelain")
        paths = []
        for line in status.stdout.splitlines():
            path = line[3:].strip()
            paths.extend(p.strip() for p in path.split(" -> ")) if " -> " in path else paths.append(path)
        paths = [p for p in paths if p]

    by_file = {}
    for row in rows():
        if row["file"] in paths:
            by_file.setdefault(row["file"], []).append(row)

    if not by_file:
        print("no manifest row anchors %s" % (", ".join(paths) if paths else "anything you have changed"))
        return 0

    broken = 0
    for path in sorted(by_file):
        print("\n%s" % path)
        try:
            body = open(os.path.join(ROOT, path), encoding="utf-8").read()
        except OSError as missing:
            print("  cannot read it: %s" % missing)
            broken += len(by_file[path])
            continue
        for row in sorted(by_file[path], key=lambda r: r["id"]):
            hits = body.count(row["anchor"])
            where = ("line %d" % (body[:body.index(row["anchor"])].count("\n") + 1)) if hits == 1 else "—"
            state = "ok" if hits == 1 else "BROKEN: occurs %d time(s)" % hits
            broken += hits != 1
            print("  %-9s %-30s %-28s %s" % (where, row["id"], state, row["subject"]))
    if broken:
        print("\n%d anchor(s) no longer resolve. Re-anchor the row on a line that still exists and replay it; "
              "the claim is still true, only its address moved." % broken)
    else:
        print("\nAll anchors resolve. Editing an anchored line is fine — move the row with it.")
    return 1 if broken else 0


def collect_coverage(wanted):
    """Record which project classes each subject loads, so the skip rule can stop guessing from module names.

    Measured by running the test under `-Xlog:class+load`, not by an instrumentation plugin. Loading is a coarser
    signal than execution — a class loaded and never called still counts — and coarser is the safe direction
    here, since over-recording a dependency costs a replay and under-recording costs a missed decay.

    Collection is per subject CLASS, because that is what a test run selects; the rows sharing a subject share
    its record. It is also incremental by design: name the subjects to collect, or collect the lot. A subject
    with no record simply falls back to the module rule, so this can be paid for a few subjects at a time,
    starting with the ones carrying the most rows.
    """
    subjects = sorted({r["subject"].split("#")[0]: r for r in rows()}.items())
    if wanted:
        subjects = [(name, row) for name, row in subjects if name in wanted]
        missing = set(wanted) - {name for name, _ in subjects}
        if missing:
            raise SystemExit("no manifest row has subject: %s" % ", ".join(sorted(missing)))

    coverage = read_coverage()
    head = head_commit()
    log = os.path.join(ROOT, "target-class-load.log")
    for name, row in subjects:
        if os.path.exists(log):
            os.remove(log)
        result = mvn(["-pl", row["module"], "test", "-Dtest=" + name,
                      "-Dsurefire.failIfNoSpecifiedTests=false",
                      "-DargLine=-Xlog:class+load=info:file=" + log])
        if not os.path.exists(log):
            print("  %-42s no class-load log — left on the module rule" % name)
            continue
        with open(log, encoding="utf-8", errors="replace") as handle:
            classes = set(re.findall(r"\b" + re.escape(CLASS_PREFIX) + r"[A-Za-z0-9_.$]+", handle.read()))
        classes = {c.split("$")[0] for c in classes}
        os.remove(log)
        # A run that did not exercise the subject -- a compile error, or a selector that matched no test --
        # would be recorded as "depends on almost nothing" and skip its rows forever, which is the one way this
        # feature could hide a decay rather than save a replay. So the check is whether the TEST RAN, asked two
        # ways: surefire reported a non-zero count, and the subject's own class appears in the load log. A
        # class-count floor was the first cut and it was wrong in the interesting direction -- it rejected
        # HessianRouteCoverageTest, which reads sources and legitimately loads nineteen classes, and which is
        # exactly the kind of subject that has the least to re-run.
        ran = sum(int(n) for n in re.findall(r"Tests run: (\d+)", result.stdout))
        if result.returncode != 0 or ran == 0 or not any(c.endswith("." + name) for c in classes):
            print("  %-42s did not run (exit %d, %d test(s), subject %sloaded) — left on the module rule"
                  % (name, result.returncode, ran,
                     "" if any(c.endswith("." + name) for c in classes) else "not "))
            continue
        coverage[name] = (head, classes)
        print("  %-42s %d project classes" % (name, len(classes)))

    with open(COVERAGE, "w", encoding="utf-8", newline="\n") as out:  # committed, LF — see write_state
        out.write("# What each manifest subject LOADS, so the incremental skip rule can dismiss a changed class\n"
                  "# the subject never touches. Collected by `replay-falsifications.py --collect-coverage`, which\n"
                  "# runs each subject under -Xlog:class+load. A cache, not a claim: deleting it costs replays\n"
                  "# and nothing else, and a subject absent from it falls back to the module rule.\n"
                  "#\n"
                  "# Class names have '%s' stripped. The commit is when the record was taken; it is ignored\n"
                  "# once the subject's own source has moved, because the set may be different now.\n"
                  "#\n"
                  "# subject\tcommit\tclasses\n" % CLASS_PREFIX)
        for name in sorted(coverage):
            commit, classes = coverage[name]
            short = sorted(c[len(CLASS_PREFIX):] for c in classes)
            out.write("%s\t%s\t%s\n" % (name, commit, ",".join(short)))
    print("\n%d subject(s) recorded in %s" % (len(coverage), os.path.relpath(COVERAGE, ROOT)))
    return 0


def isolated(args):
    """Re-run this replay against a private worktree and a private Maven repository, and return its exit code.

    WHY A REPLAY IS EXCLUSIVE, which is a worse cost than its duration. Every row edits a file in the tree and
    every installing row publishes the injected artifact into the local Maven repository for the length of that
    row. So a replay does not merely occupy the machine — it makes the checkout and `~/.m2` untrustworthy while it
    runs, and a build started alongside it can compile against an injected source or resolve an injected jar. The
    developer's only safe move was to stop working for the length of the run.

    Both hazards are per-location, so both are answered by giving the run its own location: a detached
    `git worktree` at HEAD, and a Maven repository of its own. The worktree is created fresh each time and removed
    afterwards; the repository is seeded once by HARD-LINKING the shared one — near-instant, near-zero disk — with
    the project's own group removed so the reactor's artifacts are always rebuilt into the private copy and can
    never write through a link into the shared one.

    Uncommitted tracked changes are carried across and said so; untracked files are not, because a file git does
    not know about is not part of what a manifest row is a claim about. The ledger the run produces is copied back
    at the end, since a skip earned in the worktree is a skip that should count here.
    """
    scratch = os.environ.get("VELLUM_REPLAY_SCRATCH",
                             os.path.join(os.path.expanduser("~"), ".cache", "vellum-replay"))
    tree, repo = os.path.join(scratch, "tree"), os.path.join(scratch, "m2")
    os.makedirs(scratch, exist_ok=True)
    head = head_commit()

    # The worktree is REUSED between runs, and its build output is the reason. A fresh checkout has no target/
    # anywhere, so every isolated run would start with a cold full compile of twenty-five modules; kept, the
    # bootstrap below is incremental and costs a fraction of that. `reset --hard` is enough to make it match the
    # commit under test — an injection only ever edits tracked files, and every row restores its own.
    if os.path.isdir(os.path.join(tree, ".git")) or os.path.isfile(os.path.join(tree, ".git")):
        subprocess.run([tool("git"), "checkout", "--detach", "--force", head],
                       cwd=tree, capture_output=True, text=True)
        subprocess.run([tool("git"), "reset", "--hard", head], cwd=tree, capture_output=True, text=True)
        # `reset --hard` does not remove UNTRACKED files, and the carried diff below adds files that are
        # untracked here — so a second run's `git apply` collided with the first run's leftovers and the whole
        # replay failed before it started. `target` is excluded by name, which gitignore semantics apply at every
        # level, because those directories are the reason this worktree is kept between runs at all.
        subprocess.run([tool("git"), "clean", "-fdq", "-e", "target"], cwd=tree, capture_output=True, text=True)
    else:
        shutil.rmtree(tree, ignore_errors=True)
        git("worktree", "prune")
        added = git("worktree", "add", "--detach", tree, head)
        if added.returncode != 0:
            raise SystemExit("cannot create the replay worktree at %s:\n%s" % (tree, added.stderr))

    pending = git("diff", "HEAD").stdout
    if pending.strip():
        applied = subprocess.run([tool("git"), "apply", "-"], cwd=tree, input=pending, capture_output=True, text=True)
        if applied.returncode != 0:
            raise SystemExit("cannot carry uncommitted changes into the worktree:\n" + applied.stderr)
        print("carried %d line(s) of uncommitted tracked changes; untracked files are not"
              % len(pending.splitlines()))

    # Hard-linked from the shared repository so the third-party half costs no time and no disk — except for the
    # project's own group, which is copied for real. An install publishes its artifact by REPLACING the file, and
    # through a hard link that would write into the shared repository, which is the hazard this whole function
    # exists to remove. Copied rather than deleted: `com.humanfactor.emf` also holds a build plugin that this
    # reactor does not produce, so deleting the group left the build unable to resolve its own codegen plugin.
    shared = os.path.join(os.path.expanduser("~"), ".m2", "repository")
    first_use = not os.path.isdir(repo)
    if os.path.isdir(shared):
        # Every run, not only the first. Hard links cost nothing for what is already there, and anything the
        # shared repository has gained since — a plugin a new pom needs — arrives instead of failing the next
        # replay offline. The project's own group is still copied for real, and still only once: after that it
        # belongs to this private repository, and re-copying it would discard what the bootstrap installed.
        print("%s a private Maven repository from %s (hard links)"
              % ("seeding" if first_use else "topping up", shared))
        link_tree(shared, repo)
        group = os.path.join("com", "humanfactor")
        if first_use and os.path.isdir(os.path.join(shared, group)):
            shutil.rmtree(os.path.join(repo, group), ignore_errors=True)
            shutil.copytree(os.path.join(shared, group), os.path.join(repo, group), symlinks=True)
    else:
        os.makedirs(repo, exist_ok=True)

    # The private repository holds no Vellum artifacts on its first use, and on later ones holds whatever the
    # previous run left. Rows that install nothing (`install` of `-`) run against what is already installed, so
    # the reactor is installed once here before any row runs. Without it those rows resolve last week's jars, or
    # nothing at all — which is not a wrong verdict but a missing one, reported as NO-RUN.
    print("bootstrapping the private repository from the tree under test")
    boot = subprocess.run([tool("mvn"), "-q", "-o", "-Dmaven.repo.local=" + repo, "-DskipTests", "install"],
                          cwd=tree, capture_output=True, text=True)
    if boot.returncode != 0:
        raise SystemExit("the bootstrap install failed, so no verdict here would mean anything:\n"
                         + boot.stdout[-4000:] + boot.stderr[-2000:])

    print("replaying in %s against %s — this checkout and ~/.m2 stay yours\n" % (tree, repo))
    env = dict(os.environ, VELLUM_REPLAY_M2=repo, VELLUM_REPLAY_ISOLATED="1")
    script = os.path.join(tree, "docs", "design", "tools", os.path.basename(__file__))
    code = subprocess.run([sys.executable, script] + args, env=env).returncode

    produced = os.path.join(tree, "docs", "design", "replay-state.tsv")
    if os.path.exists(produced):
        shutil.copyfile(produced, STATE)
        print("\nledger copied back to %s" % os.path.relpath(STATE, ROOT))
    return code


def module_functions():
    """Every function defined in this file, by name."""
    return {name for name, value in sorted(globals().items())
            if inspect.isfunction(value) and value.__module__ == __name__}


def classification_is_complete():
    """Every function is in exactly one of the three lists.

    Without this the classification degrades in the direction that costs nothing to nobody and quietly matters: a
    new helper called by `replay` but named in no list is, by omission, declared harmless to the ledger. The
    default has to be a decision, so an unclassified function is a failure rather than a shrug.
    """
    defined = module_functions()
    listed = VERDICT_ENGINE + SKIP_RULE + NOT_AN_INSTRUMENT
    problems = []
    for name in sorted(defined - set(listed)):
        problems.append("%s is defined and classified nowhere" % name)
    for name in sorted(set(listed) - defined):
        problems.append("%s is classified but no longer defined" % name)
    for name in sorted(listed):
        if listed.count(name) > 1:
            problems.append("%s is classified more than once" % name)
    ok = not problems
    print("  %-42s %-8s %s" % ("every function is classified, exactly once", "ok" if ok else "WRONG",
                               "%d in the verdict engine, %d in the skip rule, %d neither"
                               % (len(VERDICT_ENGINE), len(SKIP_RULE), len(NOT_AN_INSTRUMENT))
                               if ok else "; ".join(problems)))
    return 0 if ok else 1


def coverage_cases():
    """The coverage narrowing, against a real row whose subject has a real record.

    The dangerous direction is dismissal, so both halves are checked on the same row: a class the subject loads
    must still invalidate, and one it does not must not. A rule that dismissed everything would pass the second
    and fail the first, which is why the first is here at all.
    """
    coverage = read_coverage()
    if not coverage:
        print("  %-42s SKIPPED (no coverage collected)" % "the coverage narrowing")
        return 0
    cache = {}

    def since(commit):
        if commit not in cache:
            cache[commit] = changed_paths_since(commit)
        return cache[commit]

    row = next((r for r in rows()
                if coverage_for(r, coverage, since) and len(coverage_for(r, coverage, since)) > 50), None)
    if row is None:
        print("  %-42s SKIPPED (no row with a usable record)" % "the coverage narrowing")
        return 0
    loaded = coverage_for(row, coverage, since)
    scope = sorted(patched_modules(row))[0]

    def source_for(cls):
        return "%s/src/main/java/%s.java" % (scope, cls.replace(".", "/"))

    # Both files must be REAL and in the scope, and neither may be named by the subject — otherwise the case
    # proves something else. A synthetic "never loaded" path was the first cut and it failed correctly: a file
    # that did not exist when the record was taken is never dismissed, which is one of the fail-closed rules.
    named = names_referenced_by(subject_source(row))
    listed = {source_for(c) for c in loaded}
    inside = next((p for p in sorted(listed)
                   if existed_at("HEAD", p) and p.rsplit("/", 1)[-1][:-5] not in named), None)
    every = git("ls-files", scope + "/src/main/java").stdout.split()
    outside = next((p for p in every
                    if p.endswith(".java") and p not in listed and p.rsplit("/", 1)[-1][:-5] not in named), None)

    failures = 0
    for label, changed, expected in [
            ("a production class the subject loads", {inside} if inside else None, "changed"),
            ("a production class it never loads", {outside} if outside else None, None),
            ("a resource beside a class it never loads", {scope + "/src/main/resources/x.properties"}, "changed")]:
        if changed is None:
            print("  %-42s SKIPPED (no loaded class resolves to a source file)" % label)
            continue
        actual = invalidating_change(row, changed, coverage, since)
        ok = (actual is None) if expected is None else (actual is not None and expected in actual)
        failures += not ok
        print("  %-42s %-8s %s" % (label, "ok" if ok else "WRONG",
                                   "skips" if actual is None else "replays: " + actual))
    return failures


def historical_case():
    """The one real decay this manifest has recorded, replayed against the rule as a regression case.

    clientkit-validator-join went GREEN in a full replay because commit 6fad980 rewired its subject onto the
    production inbound path, so the injection into MetamodelBindings.validatorFor stopped being reached. When
    the test-module lump was narrowed, the obvious worry was that this case would start being skipped — the
    script's own header asserted for a while that it would. It does not: the file 6fad980 rewired IS that row's
    subject, so the rule invalidates on the most direct ground it has. Asserted here rather than argued, since
    the header's version of this was written from memory and was wrong.

    Degrades to a skip rather than a failure when the history is not present (a shallow clone, a rewrite).
    """
    manifest = git("show", "e76b721:docs/design/falsification-manifest.tsv")
    diff = git("diff", "--name-only", "6fad980^", "6fad980")
    if manifest.returncode != 0 or diff.returncode != 0:
        print("  %-42s SKIPPED (history not available)\n" % "the recorded decay, clientkit-validator-join")
        return 0
    line = next((l for l in manifest.stdout.splitlines() if l.startswith("clientkit-validator-join\t")), None)
    if line is None:
        print("  %-42s SKIPPED (row not in that revision)\n" % "the recorded decay, clientkit-validator-join")
        return 0
    row = dict(zip(FIELDS, line.split("\t")))
    row["raw"] = line
    reason = invalidating_change(row, set(diff.stdout.split()))
    ok = reason is not None
    print("  %-42s %-8s %s\n" % ("the recorded decay, at the commit that caused it", "ok" if ok else "WRONG",
                                 reason or "SKIPS — the rule would now miss the one decay on record"))
    return 0 if ok else 1


def self_test():
    """Exercise the skip rule against a real manifest row, and report what it would decide.

    The rule decides what NOT to run, so a bug in it is silent by construction: it can only ever cause a row to
    be skipped that should have been replayed, and the report then says "skipped" rather than anything red.
    That is the one place in this tool where being wrong looks exactly like being right, so it is checked
    directly rather than trusted.

    The row is a real one, so the case cannot drift away from the format the manifest actually uses; the
    changed-path sets are synthetic, because the point is to ask the rule about situations that are not
    currently true.
    """
    row = next((r for r in rows() if r["module"] == "repository-integration-tests"
                and subject_source(r) is not None), None)
    if row is None:
        raise SystemExit("self-test: no usable row in the manifest")
    subject = subject_source(row)
    patched = row["file"].split("/")[0]
    sibling = next((s for s in (subject_source(r) for r in rows())
                    if s and s != subject and s.startswith(row["module"] + "/src/test/")), None)
    named = sorted(names_referenced_by(subject))

    cases = [
        ("nothing changed", set(), None),
        # This script is not in any row's scopes any more. Editing it used to invalidate all 191 rows; now only a
        # change to the VERDICT ENGINE does, through the ledger's engine line, and a skip-rule or prose edit does
        # not. The case is here because the change is easy to make accidentally and expensive to make wrongly.
        ("an edit to this very script",
         {os.path.relpath(os.path.abspath(__file__), ROOT)}, None),
        ("the module it patches", {patched + "/pom.xml"}, patched + " changed"),
        ("its own subject", {subject}, "its own subject changed"),
        ("a sibling test it never names", {sibling}, None),
        ("the test module's pom", {row["module"] + "/pom.xml"}, row["module"] + " changed"),
        ("a resource in the test module",
         {row["module"] + "/src/test/resources/META-INF/services/x"}, row["module"] + " changed"),
    ]
    # A class the subject names, wherever it lives — the case the old module rule could not express at all.
    jdk = {"Override", "String", "ArrayList", "IOException", "Pattern", "Matcher", "Files", "Path", "List", "Map"}
    for name in named:
        if len(name) > 8 and name not in jdk:
            cases.append(("a class the subject names, in another module",
                          {"repository-clientkit-testkit/src/main/java/x/%s.java" % name}, "names it"))
            break


    failures = 0
    print("skip rule, against %s (subject %s)\n" % (row["id"], subject.rsplit("/", 1)[-1]))
    failures += classification_is_complete()
    failures += historical_case()
    failures += coverage_cases()
    failures += restore_preserves_timestamps()
    for label, changed, expected in cases:
        if None in changed:
            print("  %-42s SKIPPED (no fixture available)" % label)
            continue
        actual = invalidating_change(row, changed)
        ok = (actual is None) if expected is None else (actual is not None and expected in actual)
        failures += not ok
        print("  %-42s %-8s %s" % (label, "ok" if ok else "WRONG",
                                   "skips" if actual is None else "replays: " + actual))
    print("\n%d case(s) wrong" % failures)
    return 1 if failures else 0


def main():
    args = sys.argv[1:]
    if "--self-test" in args:
        return self_test()
    incremental = "--incremental" in args
    wanted = {a for a in args if not a.startswith("--")}
    unknown = ({a for a in args if a.startswith("--")}
               - {"--incremental", "--self-test", "--isolated", "--collect-coverage", "--anchors"})
    if unknown:
        raise SystemExit("unknown option: %s" % ", ".join(sorted(unknown)))
    if "--anchors" in args:
        return anchors(sorted(wanted))
    if "--collect-coverage" in args:
        return collect_coverage(wanted)
    if "--isolated" in args:
        if os.environ.get("VELLUM_REPLAY_ISOLATED"):
            raise SystemExit("--isolated inside an isolated run")
        return isolated([a for a in args if a != "--isolated"])

    all_rows = rows()
    missing = wanted - {r["id"] for r in all_rows}
    if missing:
        raise SystemExit("no such manifest id: %s" % ", ".join(sorted(missing)))
    selected = [r for r in all_rows if not wanted or r["id"] in wanted]

    state = read_state()
    coverage = read_coverage()
    skipped = []
    if incremental:
        # Rows go green at different commits, so each is diffed against its own baseline. The diffs are cached
        # per commit because most rows share a handful of them and `git diff` is the expensive part.
        diffs = {}

        def since(commit):
            """Paths changed since `commit`, cached — coverage records and ledger entries share few commits."""
            if commit not in diffs:
                diffs[commit] = changed_paths_since(commit)
            return diffs[commit]

        keep = []
        for row in selected:
            entry = state.get(row["id"])
            base = entry["commit"] if entry else None
            if base not in diffs:
                diffs[base] = changed_paths_since(base)
            skip, why = skippable(row, state, diffs[base], coverage, since)
            (skipped if skip else keep).append((row, why))
        selected = [row for row, _ in keep]
        for row, why in keep:
            print("  %-26s %-13s %s" % (row["id"], "replay", why))

    good = run(selected, state)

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
