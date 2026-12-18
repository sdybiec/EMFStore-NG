#!/usr/bin/env python3
"""Fast, offline manifest-hygiene lint for the Vellum Workbench RCP bundles (ADR 0010 phase 4).

This is the cheap first line of the split-package firewall: it encodes the ADR 0010 rules as
deterministic assertions that run with no Eclipse target platform and no network, so the most
common regressions fail in seconds with a readable message. It does NOT replace the Tycho
resolve (only a resolve catches transitive-supertype and method-chain deps); it runs before it.

WHICH BUNDLES ARE CHECKED IS DERIVED, NOT LISTED. Every directory under repository-rcp/ with a
META-INF/MANIFEST.MF whose Bundle-SymbolicName is one of ours (com.vellum.*). That replaces a
hand-maintained list of seven, which had gone three bundles short without anything noticing — and
one of the three, com.vellum.workbench.minimal, was in live breach of rule 4 below while the lint
reported OK. A list naming the bundles a rule applies to is a second place for the rule to be wrong;
this ADR's own text says "every bundle", so the code now says it too.

FRAGMENTS ARE CHECKED AGAINST THEIR HOST'S HEADERS, not skipped and not failed. A fragment is
loaded by its host's classloader and has no Import-Package or Require-Bundle of its own to speak of
— it inherits them — so a naive per-bundle rule 3 or 4 demands headers that must NOT be there and
reds a correct manifest. For a fragment the coverage sets are therefore the UNION of its own headers
and its host's, which is what the OSGi runtime actually gives it. Two asymmetries are deliberate:

  * rule 4's first half (no Require-Bundle may name an SDK bundle) is checked against the fragment's
    OWN Require-Bundle only. The host's is checked when the host is checked, and reporting one
    violation twice teaches a reader that the fragment has a problem it cannot fix;
  * an UNRESOLVABLE Fragment-Host is an error, not a skip. A fragment whose host is not one of our
    bundles has no computable coverage, and reporting OK for it would be the vacuous pass this
    file's anti-vacuity floor exists to prevent. It says so and exits non-zero.

This was deferred once as "a change to what this gate asserts" and is deliberate now. What it buys:
com.vellum.workbench.app.tests, the one fragment in this tree, goes from uncovered to covered, and
a second fragment is covered by existing rather than by someone remembering this paragraph.

Checks, per bundle:
  1. Header well-formedness  — Import-Package / Require-Bundle unfold cleanly, no empty tokens
     (a stray trailing comma or blank continuation line).
  2. Split-package invariant — the platform ships several org.eclipse.ui* packages (org.eclipse.ui,
     org.eclipse.ui.part, org.eclipse.ui.dialogs, org.eclipse.ui.actions) split across
     org.eclipse.ui.workbench and org.eclipse.ui.ide, and both are in the target (SWTBot's eclipse
     finder needs ui.ide). So NONE of them may appear in Import-Package; a bundle whose source uses
     them MUST name org.eclipse.ui in Require-Bundle instead. (ADR 0010.)
  3. Import coverage         — every org.eclipse.* / org.osgi.* package a bundle's source imports
     is either listed in its Import-Package or provided by a Require-Bundle entry (a bundle's
     symbolic name prefixes the packages it exports, e.g. Require-Bundle: org.eclipse.swtbot.
     swt.finder covers org.eclipse.swtbot.swt.finder.widgets, and Require-Bundle: org.eclipse.ui
     covers the split packages). Catches a dropped direct import. Transitive/supertype deps are out
     of scope here — that is the Tycho resolve's job.
  4. SDK consumption shape — no Require-Bundle names a com.humanfactor.emf.repository* bundle (the SDK
     is bnd-wrapped and consumed BY PACKAGE), and every SDK package a bundle's source imports is in its
     Import-Package. Checked as a pair: forbidding the Require-Bundle without requiring the imports
     would just move the breakage to the resolve.

Rule 4 has the same blind spot as rule 3, and a resolve has already found it twice: a package reached
only through a method chain is in no `import` statement, so this pass cannot see it. Its symptom differs
from rule 3's -- the bnd-wrapped jar stays on the compile classpath, so an unimported SDK package fails
as `Access restriction: The method 'X.m(..)' is not API` rather than `Unresolved requirement`. That
message names a method and never the word "package", which is why it is written down here.

Exit non-zero on any violation. Intended to run in CI (the workbench job of .github/workflows/ci.yml)
and to be runnable by hand: `python3 repository-rcp/tools/check-split-packages.py`.
"""
from __future__ import annotations

import os
import re
import sys

# Packages the Eclipse platform ships split across org.eclipse.ui.workbench and org.eclipse.ui.ide.
# Both exporters are always present in the target, so these must be consumed by Require-Bundle
# (naming the one bundle), never by Import-Package. See ADR 0010. This set is empirical: each entry
# was confirmed by a Tycho resolve failing on it (org.eclipse.ui.actions — ActionFactory in the
# workbench, IDE actions like BuildAction in org.eclipse.ui.ide — was the fourth to surface).
SPLIT_PACKAGES = {
    "org.eclipse.ui",
    "org.eclipse.ui.part",
    "org.eclipse.ui.dialogs",
    "org.eclipse.ui.actions",
}
SPLIT_OWNER_BUNDLE = "org.eclipse.ui"  # the workbench bundle that disambiguates these packages

RCP_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# Ours, as opposed to the three org.eclipse.emf.examples.* bundles vendored into this tree: those are
# generated EMF sample code and not ours to reshape, so ADR 0010's posture is not theirs to follow.
OUR_BUNDLE_PREFIX = "com.vellum."

# Anti-vacuity: a discovery walk that silently finds nothing reports OK, which is the worst possible
# answer from a gate. Two bundles that cannot legitimately disappear stand in for a count — a floor
# written as a number would be the hand-maintained thing this derivation exists to remove.
MUST_BE_FOUND = {"com.vellum.workbench.ui", "com.vellum.workbench.app"}

IMPORT_RE = re.compile(r"^import\s+(?:static\s+)?((?:org\.eclipse|org\.osgi)\.[A-Za-z0-9_.]+)\s*;")

# The Vellum SDK's OSGi bundles are named groupId.artifactId, so every one of them starts with this.
# ADR 0010's Context names the asymmetry this guards: the SDK is meant to be consumed BY PACKAGE (it is
# bnd-wrapped with generated manifests), and taking it by Require-Bundle is the half the ADR calls redundant.
# Seven workbench bundles did exactly that until phase 2 was finished, which is why this rule exists:
# nothing failed when they did, so nothing would notice the next bundle doing it again.
SDK_BUNDLE_PREFIX = "com.humanfactor.emf.repository"
SDK_IMPORT_RE = re.compile(r"^import\s+(?:static\s+)?(com\.humanfactor\.[A-Za-z0-9_.]+)\s*;")
TYPE_TAIL_RE = re.compile(r"(\.[A-Z][A-Za-z0-9_]*)+$")


def unfold(path: str) -> list[str]:
    """Unfold an OSGi/RFC822 manifest: a line beginning with a space continues the previous one."""
    out: list[str] = []
    with open(path, encoding="utf-8") as fh:
        for line in fh.read().split("\n"):
            if line[:1] == " " and out:
                out[-1] += line[1:]
            else:
                out.append(line)
    return out


def header_values(lines: list[str], header: str) -> str:
    for ln in lines:
        if ln.startswith(header + ":"):
            return ln[len(header) + 1:]
    return ""


def parse_list(raw: str) -> tuple[list[str], list[str]]:
    """Return (packages, empty_tokens). Package = text before the first ';' of each comma item."""
    pkgs, empties = [], []
    for part in raw.split(","):
        pkg = part.strip().split(";")[0].strip()
        if pkg:
            pkgs.append(pkg)
        elif part.strip() == "" and raw.strip():
            empties.append(part)
    return pkgs, empties


def source_packages(bundle_dir: str) -> set[str]:
    """Distinct org.eclipse.* / org.osgi.* packages imported by the bundle's Java sources."""
    pkgs: set[str] = set()
    src = os.path.join(bundle_dir, "src")
    for root, _dirs, files in os.walk(src):
        for name in files:
            if not name.endswith(".java"):
                continue
            with open(os.path.join(root, name), encoding="utf-8") as fh:
                for line in fh:
                    m = IMPORT_RE.match(line.strip())
                    if not m:
                        continue
                    fqn = m.group(1)
                    pkg = TYPE_TAIL_RE.sub("", fqn)  # strip trailing .Type[.Nested] segments
                    if pkg:
                        pkgs.add(pkg)
    return pkgs


def sdk_packages(bundle_dir: str) -> set[str]:
    """Distinct Vellum SDK packages imported by the bundle's Java sources."""
    pkgs: set[str] = set()
    src = os.path.join(bundle_dir, "src")
    for root, _dirs, files in os.walk(src):
        for name in files:
            if not name.endswith(".java"):
                continue
            with open(os.path.join(root, name), encoding="utf-8") as fh:
                for line in fh:
                    m = SDK_IMPORT_RE.match(line.strip())
                    if not m:
                        continue
                    pkg = TYPE_TAIL_RE.sub("", m.group(1))
                    if pkg:
                        pkgs.add(pkg)
    return pkgs


def our_bundles() -> tuple[list[str], dict[str, str]]:
    """Every one of our bundle directories under RCP_ROOT, and a symbolic-name → directory index.

    Keyed on the manifest rather than the directory name: a directory is a bundle because it has a
    META-INF/MANIFEST.MF and it is ours because the Bundle-SymbolicName says so. Nothing here depends
    on a directory being named after its bundle, which is also why the index is needed at all — a
    fragment names its host by symbolic name, not by directory.
    """
    bundles: list[str] = []
    by_name: dict[str, str] = {}
    for entry in sorted(os.listdir(RCP_ROOT)):
        mf = os.path.join(RCP_ROOT, entry, "META-INF", "MANIFEST.MF")
        if not os.path.isfile(mf):
            continue
        symbolic = symbolic_name(unfold(mf))
        if not symbolic.startswith(OUR_BUNDLE_PREFIX):
            continue
        bundles.append(entry)
        by_name[symbolic] = entry
    return bundles, by_name


def symbolic_name(lines: list[str]) -> str:
    """The Bundle-SymbolicName with its directives stripped (`...;singleton:=true` → `...`)."""
    return header_values(lines, "Bundle-SymbolicName").strip().split(";")[0].strip()


def fragment_host(lines: list[str]) -> str | None:
    """The host's symbolic name for a fragment, or None for an ordinary bundle."""
    raw = header_values(lines, "Fragment-Host").strip()
    return raw.split(";")[0].strip() or None if raw else None


def check_bundle(bundle: str, by_name: dict[str, str]) -> list[str]:
    bundle_dir = os.path.join(RCP_ROOT, bundle)
    mf = os.path.join(bundle_dir, "META-INF", "MANIFEST.MF")
    if not os.path.isfile(mf):
        return [f"{bundle}: MANIFEST.MF not found at {mf}"]

    lines = unfold(mf)
    imports, imp_empty = parse_list(header_values(lines, "Import-Package"))
    requires, req_empty = parse_list(header_values(lines, "Require-Bundle"))
    import_set = set(imports)
    require_set = set(requires)
    own_require_set = set(require_set)  # rule 4a is about what THIS manifest asks for, not the host's
    errs: list[str] = []

    # A fragment is loaded by its host's classloader, so what covers its source is the UNION of its
    # own headers and the host's. Computing that is the whole of the Fragment-Host support; the rest
    # of this function then reads exactly as it did for an ordinary bundle.
    host = fragment_host(lines)
    if host is not None:
        host_dir = by_name.get(host)
        if host_dir is None:
            # Not a skip. A fragment whose host is not one of our bundles has no computable coverage,
            # and an OK for it is the vacuous pass the floor in main() exists to prevent.
            return [f"{bundle}: Fragment-Host names '{host}', which is not one of this tree's bundles, "
                    f"so its inherited Import-Package / Require-Bundle cannot be resolved and rules 3 "
                    f"and 4 cannot be applied. Point it at a com.vellum.* bundle, or teach this lint "
                    f"how to read that host's manifest."]
        host_lines = unfold(os.path.join(RCP_ROOT, host_dir, "META-INF", "MANIFEST.MF"))
        host_imports, _ = parse_list(header_values(host_lines, "Import-Package"))
        host_requires, _ = parse_list(header_values(host_lines, "Require-Bundle"))
        import_set |= set(host_imports)
        require_set |= set(host_requires)
        require_set.add(host)  # the host's own exported packages are on the fragment's classpath

    # 1. Header well-formedness.
    if imp_empty:
        errs.append(f"{bundle}: Import-Package has an empty token (stray trailing comma?)")
    if req_empty:
        errs.append(f"{bundle}: Require-Bundle has an empty token (stray trailing comma?)")

    # 2. Split-package invariant: no split package in Import-Package.
    for pkg in sorted(import_set & SPLIT_PACKAGES):
        errs.append(
            f"{bundle}: '{pkg}' is a platform split package (workbench+ide) and must NOT be in "
            f"Import-Package; consume it via Require-Bundle: {SPLIT_OWNER_BUNDLE} (ADR 0010)."
        )

    used = source_packages(bundle_dir)
    uses_trio = used & SPLIT_PACKAGES
    if uses_trio and SPLIT_OWNER_BUNDLE not in require_set:
        errs.append(
            f"{bundle}: source uses split package(s) {sorted(uses_trio)} but Require-Bundle does "
            f"not name '{SPLIT_OWNER_BUNDLE}'; add it so the split packages resolve unambiguously (ADR 0010)."
        )

    # 3. Import coverage for non-split platform packages. A package is covered if it is imported
    #    by name, or provided by a required bundle — either because the bundle's symbolic name prefixes
    #    the package (the common case), or because a sibling required bundle in this tree actually
    #    Export-Packages it (EMF-generated bundles export a package unrelated to their symbolic name,
    #    e.g. org.eclipse.emf.examples.library exports org.eclipse.emf.examples.extlibrary).
    sibling_exports: set[str] = set()
    for r in require_set:
        sib_mf = os.path.join(RCP_ROOT, by_name.get(r, r), "META-INF", "MANIFEST.MF")
        if os.path.isfile(sib_mf):
            exp, _ = parse_list(header_values(unfold(sib_mf), "Export-Package"))
            sibling_exports.update(exp)

    def provided_by_require(pkg: str) -> bool:
        if pkg in sibling_exports:
            return True
        return any(pkg == r or pkg.startswith(r + ".") for r in require_set)

    for pkg in sorted(used):
        if pkg in SPLIT_PACKAGES:
            continue  # governed by the Require-Bundle check above
        if pkg not in import_set and not provided_by_require(pkg):
            errs.append(
                f"{bundle}: source imports '{pkg}' but it is neither in Import-Package nor provided "
                f"by a Require-Bundle (a Tycho resolve may still surface transitive deps this lint "
                f"cannot see)."
            )
    # 4. The SDK is consumed BY PACKAGE. ADR 0010's posture is Import-Package-first, and its Context
    #    names the workbench's one inconsistency: taking the bnd-wrapped SDK by Require-Bundle while also
    #    importing its packages. Both halves are checked, because only the pair is a rule -- forbidding the
    #    Require-Bundle without requiring the imports would just move the breakage to the resolve.
    #    For a FRAGMENT this half uses its OWN Require-Bundle: a host that takes the SDK by bundle is the
    #    host's violation, reported against the host, and repeating it here would name a defect the
    #    fragment's manifest cannot fix.
    for req in sorted(r for r in own_require_set if r.startswith(SDK_BUNDLE_PREFIX)):
        errs.append(
            f"{bundle}: Require-Bundle names the SDK bundle '{req}'; the SDK is consumed by package "
            f"(it is bnd-wrapped with a generated manifest), so import the packages it needs instead (ADR 0010)."
        )

    for pkg in sorted(sdk_packages(bundle_dir)):
        if pkg not in import_set:
            errs.append(
                f"{bundle}: source imports SDK package '{pkg}' but it is not in Import-Package. With the "
                f"SDK's Require-Bundle gone there is no fallback covering it (ADR 0010 phase 2)."
            )

    return errs


def main() -> int:
    bundles, by_name = our_bundles()
    missing = MUST_BE_FOUND - set(bundles)
    if missing:
        print(
            f"Bundle discovery under {RCP_ROOT} found {len(bundles)} bundle(s) and is missing "
            f"{sorted(missing)}. Those cannot legitimately be absent, so the walk is looking in the "
            f"wrong place and a clean result here would mean nothing.",
            file=sys.stderr,
        )
        return 1

    all_errs: list[str] = []
    for bundle in bundles:
        all_errs.extend(check_bundle(bundle, by_name))
    if all_errs:
        print("Split-package / manifest-hygiene lint FAILED:\n", file=sys.stderr)
        for e in all_errs:
            print(f"  ✗ {e}", file=sys.stderr)
        print(
            "\nSee docs/adr/0010-adding-eclipse-features-without-split-packages.md.",
            file=sys.stderr,
        )
        return 1
    # Name the fragments and their hosts in the OK line. A fragment's rules 3 and 4 were satisfied partly
    # by headers that are not in its own manifest, and a reader who greps this output for what was checked
    # should be able to see that without reading this file.
    fragments = []
    for bundle in bundles:
        host = fragment_host(unfold(os.path.join(RCP_ROOT, bundle, "META-INF", "MANIFEST.MF")))
        if host is not None:
            fragments.append(f"{bundle} → {host}")
    inherited = f", {len(fragments)} against a host's headers: {'; '.join(fragments)}" if fragments else ""
    print(f"Split-package / manifest-hygiene lint OK ({len(bundles)} bundles checked{inherited}).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
