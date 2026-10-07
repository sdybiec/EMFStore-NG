#!/usr/bin/env python3
"""Fast, offline manifest-hygiene lint for the Vellum Workbench RCP bundles (ADR 0010 phase 4).

This is the cheap first line of the split-package firewall: it encodes the ADR 0010 rules as
deterministic assertions that run with no Eclipse target platform and no network, so the most
common regressions fail in seconds with a readable message. It does NOT replace the Tycho
resolve (only a resolve catches transitive-supertype and method-chain deps); it runs before it.

Checks, per bundle (the seven in BUNDLES below — do not restate the list here; it has been
wrong once already):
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

Exit non-zero on any violation. Intended to run in CI (see .github/workflows/rcp-resolve.yml)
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
BUNDLES = [
    "com.vellum.workbench.ui",
    "com.vellum.workbench.app",
    "com.vellum.workbench.emf",
    "com.vellum.workbench.samples.extlibrary",
    "com.vellum.workbench.samples.extlibrary.tests",
    "com.vellum.workbench.dev",
    "com.vellum.workbench.tests",
]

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


def check_bundle(bundle: str) -> list[str]:
    bundle_dir = os.path.join(RCP_ROOT, bundle)
    mf = os.path.join(bundle_dir, "META-INF", "MANIFEST.MF")
    if not os.path.isfile(mf):
        return [f"{bundle}: MANIFEST.MF not found at {mf}"]

    lines = unfold(mf)
    imports, imp_empty = parse_list(header_values(lines, "Import-Package"))
    requires, req_empty = parse_list(header_values(lines, "Require-Bundle"))
    import_set = set(imports)
    require_set = set(requires)
    errs: list[str] = []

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
        sib_mf = os.path.join(RCP_ROOT, r, "META-INF", "MANIFEST.MF")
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
    for req in sorted(r for r in require_set if r.startswith(SDK_BUNDLE_PREFIX)):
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
    all_errs: list[str] = []
    for bundle in BUNDLES:
        all_errs.extend(check_bundle(bundle))
    if all_errs:
        print("Split-package / manifest-hygiene lint FAILED:\n", file=sys.stderr)
        for e in all_errs:
            print(f"  ✗ {e}", file=sys.stderr)
        print(
            "\nSee docs/adr/0010-adding-eclipse-features-without-split-packages.md.",
            file=sys.stderr,
        )
        return 1
    print(f"Split-package / manifest-hygiene lint OK ({len(BUNDLES)} bundles checked).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
