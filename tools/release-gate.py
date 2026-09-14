#!/usr/bin/env python3
"""Does every place that states this project's version agree, and is the tag one of them?

WHY THIS IS A SCRIPT AND NOT STEPS IN A WORKFLOW
------------------------------------------------
A GitHub Actions workflow cannot be run here, so logic living in YAML is logic nobody executed before it ran
for real — on the one commit where being wrong is least recoverable, because a published version number cannot
be taken back. Everything a release decides that can be decided locally is decided here, where it is run on
every ordinary build (`supply-chain`) and can be falsified. The workflow is left as wiring: checkout, set up a
JDK, call this, build, publish.

WHAT DRIFTS, AND WHY IT DRIFTS SILENTLY
---------------------------------------
This project states its version in six kinds of place, in four syntaxes:

    0.1.0-SNAPSHOT   Maven poms, and the target platform's <dependency> entries
    0.1.0.qualifier  OSGi bundle manifests, feature.xml, .product
    0.1.0            the npm packages

Nothing makes them agree. The Tycho build reads the manifests, the Maven build reads the poms, the target file
reads its own copy of the coordinates, and each is correct in isolation while disagreeing with the others. A
release is the moment that stops being harmless: the p2 repository says one number, the Maven artifacts say
another, and an adopter's target platform resolves a bundle whose version does not match the jar they compiled
against.

`--tag v0.2.0` adds the release-day question: does the tag name the version this commit actually states? A tag
is then a CLAIM ABOUT A COMMIT rather than an instruction to mutate one, which is what makes a release
reproducible from the tag — check it out, build it, get those artifacts.

USAGE
    python3 tools/release-gate.py                 # do the surfaces agree? (a check, run on every build)
    python3 tools/release-gate.py --tag v0.2.0    # …and does the tag agree, and is it a release version?
    python3 tools/release-gate.py --self-test     # does this script detect the disagreements it claims to?
"""

import argparse
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# The upstream EMF example bundles keep the version they have upstream. They are the canonical
# org.eclipse.emf.examples.library* ids, regenerated from extlibrary.genmodel and maintained with the generated
# sources, so renumbering them to this project's version would be claiming authorship of somebody else's sample.
# Named here rather than filtered by a pattern, because a pattern would also swallow the next one by accident.
FOREIGN_VERSIONS = {
    "repository-rcp/org.eclipse.emf.examples.library",
    "repository-rcp/org.eclipse.emf.examples.library.edit",
    "repository-rcp/org.eclipse.emf.examples.library.editor",
}

# The npm packages under their own version line. They are published to a different registry on their own cadence
# and an adopter of @vellum/client never sees a Maven coordinate, so requiring one number across both would be
# inventing a coupling rather than recording one. Listed so that "they are not checked" is a decision on the page
# rather than an absence nobody notices.
NPM_PACKAGES_ARE_SEPARATE = True

# The number `--self-test` injects. Not a version this project will ever state, so finding it in a gate's output
# can only mean the injection reached the rule.
BAD_NUMBER = "0.9.9"


def read(path):
    with open(os.path.join(ROOT, path), encoding="utf-8") as f:
        return f.read()


def project_version():
    """The reactor parent's version — the one number everything else is compared against."""
    pom = read("pom.xml")
    # The FIRST <version> after the artifactId that names this pom, not the first in the file: the parent block
    # of a child pom and the dependencyManagement entries below are both <version> too.
    match = re.search(r"<artifactId>repository-parent</artifactId>\s*<version>([^<]+)</version>", pom)
    if not match:
        sys.exit("cannot find the reactor parent's version in pom.xml — this gate is reading the wrong file")
    return match.group(1)


def osgi_form(maven_version):
    """`0.1.0-SNAPSHOT` -> `0.1.0.qualifier`; `0.2.0` -> `0.2.0` — the spelling OSGi uses for the same number."""
    if maven_version.endswith("-SNAPSHOT"):
        return maven_version[: -len("-SNAPSHOT")] + ".qualifier"
    return maven_version


def walk(*suffixes):
    for base, dirs, files in os.walk(ROOT):
        dirs[:] = [d for d in dirs
                   if d not in ("target", "node_modules", "dist", ".git", "third-party") and not d.startswith(".")]
        for name in files:
            if name.endswith(suffixes):
                full = os.path.join(base, name)
                yield os.path.relpath(full, ROOT).replace(os.sep, "/"), full


def module_of(rel):
    """`repository-rcp/com.vellum.workbench.ui/META-INF/MANIFEST.MF` -> `repository-rcp/com.vellum.workbench.ui`."""
    parts = rel.split("/")
    return "/".join(parts[:2]) if len(parts) > 2 else parts[0]


def disagreements(version):
    """Every place whose stated version is not `version`, as (where, found, expected) triples."""
    found = []
    osgi = osgi_form(version)

    # 1. Maven: every module's parent reference. A module that has drifted resolves a different parent and
    #    inherits a different dependencyManagement, which is a much larger failure than a wrong number.
    for rel, full in walk("pom.xml"):
        if module_of(rel) in FOREIGN_VERSIONS or rel == "pom.xml":
            continue
        parent = re.search(r"<parent>(.*?)</parent>", read(rel), re.S)
        if not parent:
            continue
        stated = re.search(r"<version>([^<]+)</version>", parent.group(1))
        if stated and stated.group(1) != version:
            found.append((rel + " (parent)", stated.group(1), version))

    # 2. OSGi manifests.
    for rel, full in walk("MANIFEST.MF"):
        if module_of(rel) in FOREIGN_VERSIONS:
            continue
        stated = re.search(r"^Bundle-Version:\s*(\S+)", read(rel), re.M)
        if stated and stated.group(1) != osgi:
            found.append((rel, stated.group(1), osgi))

    # 3. Features and products, whose own version is the one on their ROOT ELEMENT.
    #
    #    Matched by element name and not by position. The first `version="…"` in either file is the XML
    #    declaration's `version="1.0"`, so a positional rule reports every feature and product in the tree as
    #    claiming version 1.0 — which it did, and which the self-test caught on its first run before this rule
    #    had ever been believed. A gate whose first output is four false positives is a gate its reader learns
    #    to skip.
    for rel, full in walk("feature.xml", ".product"):
        if module_of(rel) in FOREIGN_VERSIONS:
            continue
        root = re.search(r"<(feature|product)\s[^>]*>", read(rel), re.S)
        if not root:
            continue
        # version="0.0.0" is p2 for "whatever is there" — it is what <plugin> lines carry, never a root element.
        stated = re.search(r'\sversion="([^"]+)"', root.group(0))
        if stated and stated.group(1) != "0.0.0" and stated.group(1) != osgi:
            found.append((rel, stated.group(1), osgi))

    # 4. The target platform's own copy of this project's coordinates. It names versions by hand, so it is the
    #    surface most likely to be left behind — and the one whose staleness resolves an OLD JAR into the build
    #    rather than failing.
    target = "repository-rcp/com.vellum.workbench.target/com.vellum.workbench.target.target"
    for dep in re.finditer(r"<groupId>com\.humanfactor\.emf</groupId>\s*<artifactId>([^<]+)</artifactId>\s*"
                           r"<version>([^<]+)</version>", read(target)):
        artifact, stated = dep.group(1), dep.group(2)
        if artifact in ("emodel", "partitioning"):
            continue  # sibling products with their own versions, vendored rather than built here
        if stated != version:
            found.append((f"{target} ({artifact})", stated, version))

    # 5. The target-platform artifact reference in repository-rcp/pom.xml, which is a <version> that rule 1
    #    cannot see: it sits in target-platform-configuration's <artifact> block, not in a <parent>.
    for dep in re.finditer(r"<groupId>com\.humanfactor\.emf</groupId>\s*<artifactId>([^<]+)</artifactId>\s*"
                           r"<version>([^<]+)</version>", read("repository-rcp/pom.xml")):
        if dep.group(2) != version:
            found.append((f"repository-rcp/pom.xml ({dep.group(1)})", dep.group(2), version))

    # 6. Version-bearing ARTIFACT PATHS in scripts and tests.
    #
    #    The rule this gate did not have when it was written, and the omission was not theoretical: five files
    #    hard-code `vellum-engine-mergecore/target/vellum-engine-mergecore-0.1.0-SNAPSHOT/`, which is the
    #    directory Maven names after the version. Bump the version and that directory is called something else —
    #    so the parity harnesses, the freshness guard, the browser e2e harness and the starter template's
    #    scaffold all point at a path that no longer exists. Twenty-two CI checks, broken by a correct version
    #    bump, with every *stated* version in perfect agreement.
    #
    #    Anchored on real artifact ids rather than on a bare version pattern, so it matches a path Maven derives
    #    and not, say, a version in prose or a dependency of something else.
    artifacts = set()
    for rel, _ in walk("pom.xml"):
        stated = re.search(r"</parent>\s*<artifactId>([^<]+)</artifactId>", read(rel), re.S)
        if stated:
            artifacts.add(stated.group(1))
    if artifacts:
        naming = re.compile(r"(" + "|".join(sorted(map(re.escape, artifacts), key=len, reverse=True))
                            + r")-(\d+\.\d+\.\d+(?:-SNAPSHOT)?)")
        for rel, _ in walk(".mjs", ".js", ".ts", ".java", ".json"):
            if rel.startswith("tools/") or module_of(rel) in FOREIGN_VERSIONS:
                continue
            for hit in naming.finditer(read(rel)):
                if hit.group(2) != version:
                    found.append((f"{rel} ({hit.group(1)}-…)", hit.group(2), version))

    return found


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--tag", help="the release tag, e.g. v0.2.0 — checked against the stated version")
    parser.add_argument("--self-test", action="store_true", help="prove this script detects what it claims to")
    args = parser.parse_args()

    if args.self_test:
        return self_test()

    version = project_version()
    problems = disagreements(version)

    if args.tag:
        expected = args.tag[1:] if args.tag.startswith("v") else args.tag
        if expected != version:
            problems.append((f"the tag {args.tag}", expected, version))
        if version.endswith("-SNAPSHOT"):
            problems.append(("the version being released", version, "a release version, not a -SNAPSHOT"))

    if problems:
        print(f"the project states version {version}, and {len(problems)} place(s) disagree:\n")
        width = max(len(where) for where, _, _ in problems)
        for where, stated, expected in problems:
            print(f"  {where:<{width}}  says {stated!r}, expected {expected!r}")
        print("\nA release publishes all of these at once. Reconcile them before tagging:")
        print("  mvn versions:set -DnewVersion=X.Y.Z -DgenerateBackupPoms=false")
        print("  mvn -Ptycho -f repository-rcp/pom.xml org.eclipse.tycho:tycho-versions-plugin:set-version "
              "-DnewVersion=X.Y.Z")
        print("  …then the target file's <version> entries, which no plugin owns.")
        return 1

    scope = f" and the tag {args.tag}" if args.tag else ""
    print(f"every stated version agrees on {version}{scope}")
    return 0


def self_test():
    """Break each surface in memory and check this script notices.

    A gate made of absences passes when its own parsing stops matching, which is the failure every scan in this
    repository is written against. So each rule is exercised against a known-bad input rather than trusted.

    THE INJECTIONS ARE DERIVED FROM THE STATED VERSION, NOT SPELLED OUT. They used to be literals — replace
    `0.1.0-SNAPSHOT` here, `0.1.0.qualifier` there. The release bump rewrote every surface to plain `0.1.0`, so
    all six needles became strings that occur nowhere in the tree. `str.replace` of an absent needle is a no-op
    that raises nothing: each "corrupted" file was the original file, the gate correctly reported agreement, and
    this self-test read that agreement as six rules that do not work. Which is precisely the failure the
    self-test exists to catch, one level up — a check whose literal stopped matching — and it reported the
    diagnosis exactly backwards, blaming six working rules.

    Two things prevent the repeat. The number comes from `project_version()`, so a bump carries the injections
    with it. And an injection that finds no site is now reported AS a missing site, separately from a rule that
    failed to detect one: they need opposite fixes, and a run that cannot tell them apart sends its reader to
    rewrite the wrong half.
    """
    real = read

    stated = project_version()                          # 0.1.0, or 0.2.0-SNAPSHOT between releases
    bad = re.sub(r"^[^-]+", BAD_NUMBER, stated)         # the same syntax carrying a different number
    stated_osgi, bad_osgi = osgi_form(stated), osgi_form(bad)

    def at(pattern):
        """Rewrite the version captured by `pattern`'s single group; None when the anchor matches nothing."""
        def corrupt(text):
            hit = re.search(pattern, text)
            if not hit:
                return None
            replacement = bad_osgi if hit.group(1) == stated_osgi else bad
            return text[: hit.start(1)] + replacement + text[hit.end(1):]
        return corrupt

    # Anchored on the surrounding markup rather than on indentation, which a reformat moves and which made two
    # of these injections depend on the exact tab run in a .target file.
    maven_version = "(" + re.escape(stated) + ")"
    osgi_version = "(" + re.escape(stated_osgi) + ")"
    cases = [
        ("a module's parent version", "repository-client/pom.xml",
         at(r"<artifactId>repository-parent</artifactId>\s*<version>" + maven_version + r"</version>")),
        ("an OSGi bundle version", "repository-rcp/com.vellum.workbench.ui/META-INF/MANIFEST.MF",
         at(r"Bundle-Version: " + osgi_version)),
        ("a feature version", "repository-rcp/com.vellum.sdk.feature/feature.xml",
         at(r'\bversion="' + osgi_version + r'"')),
        ("a version-bearing artifact path", "vellum-engine-mergecore/parity/freshness.mjs",
         at(r"vellum-engine-mergecore-" + maven_version)),
        ("the target-platform artifact reference", "repository-rcp/pom.xml",
         at(r"<artifactId>com\.vellum\.workbench\.target</artifactId>\s*<version>" + maven_version
            + r"</version>")),
        ("the target platform's coordinates",
         "repository-rcp/com.vellum.workbench.target/com.vellum.workbench.target.target",
         at(r"<artifactId>repository-clientkit</artifactId>\s*<version>" + maven_version + r"</version>")),
    ]

    unanchored, wrong = [], []
    for name, path, corrupt in cases:
        injected = corrupt(real(path))
        if injected is None:
            print(f"  {name:<40} NO INJECTION SITE")
            unanchored.append(name)
            continue

        def patched(p, _path=path, _text=injected):
            return _text if p == _path else real(p)

        globals()["read"] = patched
        try:
            caught = any(BAD_NUMBER in found for _, found, _ in disagreements(project_version()))
        finally:
            globals()["read"] = real
        print(f"  {name:<40} {'ok' if caught else 'NOT DETECTED'}")
        if not caught:
            wrong.append(name)

    if unanchored:
        print(f"\n{len(unanchored)} injection(s) found nothing to corrupt, so THIS SELF-TEST is stale, not the "
              f"rules it names.")
        print(f"The tree no longer states {stated!r} / {stated_osgi!r} where the anchor above looks for it. "
              f"Those rules are\nunproven rather than broken — re-anchor them before concluding anything about "
              f"the gate itself.")
    if wrong:
        print(f"\n{len(wrong)} rule(s) did not detect their own injection, so this gate is not checking them")
    if unanchored or wrong:
        return 1
    print(f"\nevery rule detected its injection against the stated version {stated}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
