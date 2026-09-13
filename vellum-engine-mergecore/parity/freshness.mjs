/**
 * Is a prebuilt artifact behind the sources it was built from?
 *
 * <p>Three builds in this repository run against something prebuilt rather than compiled from source, and each is
 * a place where a green result can describe code that is not in the tree. This module covers the two on the
 * JavaScript side; the third — the Vellum jars in the Maven local repository, which the Tycho build resolves — is
 * guarded by a `validate`-phase check in `repository-rcp/pom.xml`.
 *
 * <p><b>Why it lives here rather than in the e2e harness.</b> It started next to the browser harnesses, which
 * meant the Node torture tier and the five parity harnesses — every other consumer of the transpiled engine —
 * had no check at all. That is not a hypothetical: the engine-soak tier ran green against a bundle two rebuilds out of date
 * while browser-storage and multi-process refused to start, because engine-soak loads the bundle directly through {@link ./load-bundle.mjs} and
 * never went near the harness. The parity harnesses are the worse case, since a stale bundle there means the
 * Java-vs-JS byte-parity corpus is agreeing with an engine nobody is shipping.
 *
 * <p>So the engine-bundle rule sits beside the loader that every one of them calls, and the loader enforces it.
 * A new harness gets the check by loading the engine, which is the only way to forget it that also stops working.
 */
import { existsSync, readdirSync, statSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
export const REPO_ROOT = resolve(HERE, "..", "..");

/** Set to `1` to downgrade every freshness refusal to a warning — for deliberately running against an old build. */
export const OVERRIDE = "VELLUM_SKIP_FRESHNESS";

export const lenient = () => process.env[OVERRIDE] === "1";

/** The newest mtime (ms) under `dir`, recursively, with the file that carries it. */
export function newestUnder(dir) {
  if (!existsSync(dir)) return { at: 0, path: null };
  let newest = { at: 0, path: null };
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const child = join(dir, entry.name);
    const found = entry.isDirectory() ? newestUnder(child) : { at: statSync(child).mtimeMs, path: child };
    if (found.at > newest.at) newest = found;
  }
  return newest;
}

/** The newest mtime among several files or directories, whichever exist. */
export function newestOf(paths) {
  let newest = { at: 0, path: null };
  for (const p of paths) {
    if (!existsSync(p)) continue;
    const found = statSync(p).isDirectory() ? newestUnder(p) : { at: statSync(p).mtimeMs, path: p };
    if (found.at > newest.at) newest = found;
  }
  return newest;
}

export const BUNDLE_DIR = join(REPO_ROOT, "vellum-engine-mergecore/target/vellum-engine-mergecore-0.1.0-SNAPSHOT");

const BUNDLE_REBUILD = "mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore clean package -DskipTests";

/**
 * The transpiled engine's inputs: the three source roots `vellum-engine-mergecore/pom.xml` names (`core.src`,
 * `client.src`, and its own), plus the pom itself — whose antrun `replace` rules rewrite the copied sources, and
 * so change what the transpiler sees without any source file changing.
 *
 * @returns {{what: string, source: string, hint: string} | null} the staleness, or null when the bundle is current
 *          or absent (absent is not this module's problem — callers report a missing bundle themselves)
 */
export function engineBundleStaleness() {
  if (!existsSync(BUNDLE_DIR)) return null;
  const source = newestOf([
    join(REPO_ROOT, "repository-core/src/main/java"),
    join(REPO_ROOT, "repository-client/src/main/java"),
    join(REPO_ROOT, "vellum-engine-mergecore/src/main/java"),
    join(REPO_ROOT, "vellum-engine-mergecore/pom.xml"),
  ]);
  if (source.at <= newestUnder(BUNDLE_DIR).at) return null;
  return { what: "the transpiled engine bundle", source: source.path, hint: BUNDLE_REBUILD };
}

/** Renders one staleness for a console, paths relative to the repo root. */
export function describe({ what, source, hint }, label = "STALE") {
  return `${label}: ${what} is older than its sources\n`
    + `       newer: ${source.replace(REPO_ROOT + "/", "")}\n`
    + `       rebuild: ${hint}`;
}

/**
 * Refuses to continue when the engine bundle is behind its sources. Called by the loader, so every consumer of
 * the transpiled engine is covered whether or not its author thought about it.
 */
export function requireFreshEngineBundle() {
  const stale = engineBundleStaleness();
  if (!stale) return;
  if (lenient()) {
    console.warn(describe(stale, "WARN"));
    return;
  }
  throw new Error(
    `${describe(stale)}\n\n`
      + "This harness would run against an engine that is not the one in your working tree and report a result "
      + `that looks real. Set ${OVERRIDE}=1 to run anyway.`,
  );
}
