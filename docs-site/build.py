#!/usr/bin/env python3
"""Builds the docs site strict, then proves its guards fire. The CI tier for docs-site/.

    python3 docs-site/build.py                    # the CI check
    python3 docs-site/build.py --site-dir _site   # the same, then the site itself, for docs-pages to publish

Two halves, and the second is why this is a script rather than a bare `mkdocs build` step:

1. **The build.** `mkdocs build --strict` over docs-site/mkdocs.yml, into a temporary directory, so nothing lands in
   the tree. It must also report checking at least MIN_SOURCE_BLOCKS code blocks against their sources: the hook's
   marker pattern is a parse, and a parse that stops matching checks nothing and passes. The floor is a bound, not
   a count, so adding a block never breaks it.
   And every file the site serves from the repository's docs/ tree must be linked from some page: the site is
   public while the repository is private, and the hook mounts only what a page links, so a file served and
   linked nowhere means that narrowing has stopped working.
2. **The injections.** A temporary copy of docs-site/ gets one fault at a time: a code block that drifts from its
   source, a block naming a section that does not exist, a link to a page that does not exist, an image that does
   not exist. Each build must fail, naming the fault. A guard made of absences passes when it stops looking, so
   this half is what says the first half's green means something. It found two faults before the tier existed:
   `-q` hides warnings, and in strict mode a hidden warning does not fail the build, so every injection "passed";
   and a renamed start marker read as drift rather than as a missing section.

MkDocs is not a prerequisite of this repository, so the script provisions its own: a virtualenv under
~/.cache/vellum (override with VELLUM_DOCS_VENV), keyed by the hash of docs-site/requirements.txt, so a pin change
makes a fresh one and nothing stale is reused. It lives outside the tree because the whole-tree scans
(WorkingTreeLineEndingsTest among them) would otherwise walk thousands of third-party files. The first run needs
PyPI; later runs need nothing.

Why a Python script rather than a `mkdocs` step in the workflow: vellum-client-web/run-ci-tiers.mjs derives the
local checks from the workflow YAML, and it recognises `python3 <script>.py` as a check. A bare `mkdocs build`
would run in CI and never locally, which is the drift that runner exists to end.
"""

import argparse
import hashlib
import os
import posixpath
import re
import shutil
import subprocess
import sys
import tempfile
import venv

SITE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(SITE)
REQUIREMENTS = os.path.join(SITE, "requirements.txt")
MIN_SOURCE_BLOCKS = 5
# The same kind of floor for the drawn-from lock: a front matter the hook stopped reading would check no note and pass.
MIN_DRAWN_FROM = 6

GUIDE = "pages/guides/share-and-sync.md"
CONCEPTS = "pages/concepts/how-sync-works.md"

# (name, file under docs-site/, text to replace, replacement, what the failed build must say)
INJECTIONS = [
    ("a code block drifts from its source", GUIDE,
     'bob.push("bob retitles (resolved)");', 'bob.push("bob retitles");',
     "no longer matches the source"),
    ("a block names a section that is gone", GUIDE,
     "#resolve -->", "#no-such-section -->",
     "no section 'no-such-section'"),
    ("a link to a page that does not exist", GUIDE,
     "(../concepts/how-sync-works.md)", "(../concepts/no-such-page.md)",
     "no-such-page.md"),
    ("an image that does not exist", CONCEPTS,
     "docs/diagrams/sync-protocol.svg", "docs/diagrams/no-such-diagram.svg",
     "no-such-diagram.svg"),
    ("the hook publishes an allowed file no page links", "hooks.py",
     "queue = sorted(linked)", "queue = sorted(linked | {'docs/diagrams/benchmark-index.svg'})",
     "linked from no page: docs/diagrams/benchmark-index.svg"),
    ("a page links an explainer that links private claude.ai artifacts", GUIDE,
     "- [How sync works](../concepts/how-sync-works.md)",
     "- [How sync works](../concepts/how-sync-works.md), and "
     "[conflicts](../../../docs/design/rendered/customizing-conflict-detection.html)",
     "links a claude.ai artifact"),
    ("a page links a design note outside a contributors box", GUIDE,
     "- [How sync works](../concepts/how-sync-works.md)",
     "- [How sync works](../concepts/how-sync-works.md), and [its note](../../../docs/design/sync-and-rebase.md)",
     "outside a contributors box"),
    ("a note a deep dive is drawn from has changed", "pages/concepts/conflicts-and-merging.md",
     "  docs/design/the-conflict-inbox.md: ", "  docs/design/the-conflict-inbox.md: 0",
     "has changed since the page was checked against it"),
]


def fail(message):
    print("docs-site: FAIL — " + message, file=sys.stderr)
    sys.exit(1)


def python_with_mkdocs():
    with open(REQUIREMENTS, "rb") as pins:
        key = hashlib.sha256(pins.read()).hexdigest()[:12]
    home = os.environ.get("VELLUM_DOCS_VENV") or os.path.join(
        os.path.expanduser("~"), ".cache", "vellum", "docs-site-" + key)
    bindir = "Scripts" if os.name == "nt" else "bin"
    python = os.path.join(home, bindir, "python.exe" if os.name == "nt" else "python")
    stamp = os.path.join(home, "installed")
    if not os.path.exists(stamp):
        print("docs-site: provisioning MkDocs in " + home)
        venv.create(home, with_pip=True, clear=True)
        subprocess.run([python, "-m", "pip", "install", "--quiet", "--disable-pip-version-check",
                        "-r", REQUIREMENTS], check=True)
        open(stamp, "w").close()
    return python


def build(python, config, keep=None):
    """Runs a strict build of `config`, into `keep` or a temporary directory; returns (exit code, output)."""
    out = keep or tempfile.mkdtemp(prefix="vellum-docs-site-")
    try:
        env = dict(os.environ, NO_MKDOCS_2_WARNING="1", VELLUM_DOCS_ROOT=ROOT)
        # Never -q: it hides warnings, and a hidden warning does not fail a strict build.
        run = subprocess.run([python, "-m", "mkdocs", "build", "--strict", "-f", config, "-d", out],
                             env=env, capture_output=True, text=True)
        output = run.stdout + run.stderr
        if run.returncode == 0:
            unlinked = unlinked_repository_files(out)
            if unlinked:
                return 1, output + "\npublished from the repository but linked from no page: " + ", ".join(unlinked)
        return run.returncode, output
    finally:
        if keep is None:
            shutil.rmtree(out, ignore_errors=True)


def unlinked_repository_files(site):
    """Files the site serves from the repository's docs/ tree that no built page or explainer links."""
    served = set()
    for folder, _, names in os.walk(os.path.join(site, "docs")):
        served.update(os.path.relpath(os.path.join(folder, n), site).replace(os.sep, "/") for n in names)
    referenced = set()
    for folder, _, names in os.walk(site):
        for name in names:
            if not name.endswith(".html"):
                continue
            here = os.path.relpath(folder, site).replace(os.sep, "/")
            with open(os.path.join(folder, name), encoding="utf-8", errors="replace") as page:
                for target in re.findall(r'(?:href|src)="([^"#?]+)', page.read()):
                    if re.match(r'^[a-z][a-z0-9+.-]*:', target) or target.startswith("/"):
                        continue
                    referenced.add(posixpath.normpath(posixpath.join(here, target)))
    return sorted(served - referenced)


def main():
    parser = argparse.ArgumentParser(description="Build the docs site strict, then prove its guards fire.")
    parser.add_argument("--site-dir", help="after every check passes, build the site into this directory")
    args = parser.parse_args()
    python = python_with_mkdocs()

    code, output = build(python, os.path.join(SITE, "mkdocs.yml"))
    if code != 0:
        print(output, file=sys.stderr)
        fail("the site does not build strict, or serves a file from docs/ that no page links (see above)")
    checked = re.search(r"checked (\d+) code block\(s\) against their sources", output)
    if not checked or int(checked.group(1)) < MIN_SOURCE_BLOCKS:
        print(output, file=sys.stderr)
        fail("the build checked %s code block(s) against their sources, fewer than %d: the hook's marker "
             "pattern is checking less than the pages hold" % (checked.group(1) if checked else "no",
                                                                 MIN_SOURCE_BLOCKS))
    locked = re.search(r"checked (\d+) drawn-from note\(s\)", output)
    if not locked or int(locked.group(1)) < MIN_DRAWN_FROM:
        print(output, file=sys.stderr)
        fail("the build checked %s drawn-from note(s), fewer than %d: the deep dives' lock is checking less than "
             "their front matter names" % (locked.group(1) if locked else "no", MIN_DRAWN_FROM))
    print("docs-site: builds strict; %s code blocks checked against their sources, %s notes against their locks"
          % (checked.group(1), locked.group(1)))

    for name, relative, old, new, expected in INJECTIONS:
        copy = tempfile.mkdtemp(prefix="vellum-docs-inject-")
        try:
            site = os.path.join(copy, "docs-site")
            shutil.copytree(SITE, site, ignore=shutil.ignore_patterns("site", "__pycache__"))
            target = os.path.join(site, relative)
            with open(target, encoding="utf-8") as page:
                text = page.read()
            if text.count(old) != 1:
                fail("injection '%s' did not apply: %r is not in %s exactly once, so it would test nothing"
                     % (name, old, relative))
            with open(target, "w", encoding="utf-8") as page:
                page.write(text.replace(old, new))
            code, output = build(python, os.path.join(site, "mkdocs.yml"))
            if code == 0:
                fail("injected '%s' and the strict build passed" % name)
            if expected not in output:
                print(output, file=sys.stderr)
                fail("injected '%s': the build failed, but not by naming %r" % (name, expected))
            print("docs-site: injected %s — refused, as it must be" % name)
        finally:
            shutil.rmtree(copy, ignore_errors=True)

    if args.site_dir:
        # Written last, so a site that failed any check above is never there to publish.
        code, output = build(python, os.path.join(SITE, "mkdocs.yml"), keep=os.path.abspath(args.site_dir))
        if code != 0:
            print(output, file=sys.stderr)
            fail("the site built strict a moment ago and not now")
        print("docs-site: wrote the site to " + args.site_dir)

    print("docs-site: PASS — builds strict, and all %d injections were refused" % len(INJECTIONS))


if __name__ == "__main__":
    main()
