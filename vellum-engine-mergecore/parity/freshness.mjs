/**
 * Is a prebuilt artifact behind the sources it was built from?
 *
 * <p>Four builds in this repository run against something prebuilt rather than compiled from source, and each is
 * a place where a green result can describe code that is not in the tree. This module holds the rules for the
 * three on the JavaScript side — the transpiled engine bundle, the `file:`-linked package dists, and (through
 * {@link newestOf}, from the e2e harness) the server dist. The fourth — the Vellum jars in the Maven local
 * repository, which the Tycho build resolves — is guarded by a `validate`-phase check in `repository-rcp/pom.xml`.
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
import { existsSync, readFileSync, readdirSync, statSync } from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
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

export const BUNDLE_DIR = join(REPO_ROOT, "vellum-engine-mergecore/target/vellum-engine-mergecore-0.2.3");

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
    // `relative` and not a string replace: on Windows the paths are `\`-separated, so a `/`-spelled literal
    // never matches and the refusal prints an absolute path. Cosmetic -- the verdict is unaffected -- but it
    // is the same shape as three of the six defects the Windows build was added to catch, where a `/`-spelled
    // comparison changed an answer rather than a message.
    + `       newer: ${relative(REPO_ROOT, source)}\n`
    + `       rebuild: ${hint}`;
}

/**
 * The JavaScript packages in this checkout, as a graph: what each one publishes and what it links by `file:`.
 *
 * <p>`@vellum/client` compiles to `vellum-client-web/dist`, and five packages depend on it as
 * `file:../vellum-client-web`; three more depend on those. Every one of them consumes its dependency through
 * `dist` — `exports` and `types` both point there — so a dist is a prebuilt artifact in exactly the sense the
 * engine bundle is, and a consumer reading a stale one is testing against code that is not in the tree.
 *
 * <p>Derived rather than listed, like the server dist's inputs: a directory with a `package.json` is a package,
 * and its `file:` specs are its edges. A new adapter or example app is covered by existing, with no list to
 * update — which is the only kind of coverage that survives someone adding a package in a hurry.
 *
 * @returns {Map<string, {dir: string, name: string, links: string[], source: {at: number, path: string|null},
 *          distAt: number|null}>} keyed by directory name, relative to the repo root
 */
export function linkedPackages(root = REPO_ROOT) {
  const packages = new Map();
  for (const entry of readdirSync(root, { withFileTypes: true })) {
    if (!entry.isDirectory()) continue;
    const dir = join(root, entry.name);
    const manifest = join(dir, "package.json");
    if (!existsSync(manifest)) continue;
    const json = JSON.parse(readFileSync(manifest, "utf8"));
    const specs = { ...json.dependencies, ...json.devDependencies, ...json.peerDependencies };
    const links = Object.values(specs)
      .filter((spec) => typeof spec === "string" && spec.startsWith("file:"))
      .map((spec) => relative(root, resolve(dir, spec.slice("file:".length))));
    packages.set(entry.name, {
      dir: entry.name,
      name: json.name ?? entry.name,
      links,
      // `tsconfig.json` is an input because it decides what is emitted; `package.json` is not, so that an
      // `npm install` touching it cannot invent staleness.
      source: newestOf([join(dir, "src"), join(dir, "tsconfig.json")]),
      distAt: existsSync(join(dir, "dist")) ? newestUnder(join(dir, "dist")).at : null,
    });
  }
  return packages;
}

/**
 * Which of `wanted`'s dists — and their `file:` dependencies' dists — are behind the sources they were built
 * from, deepest dependency first so the rebuilds come out in the order they have to be run.
 *
 * <h2>Staleness propagates along the links, and that is the whole point</h2>
 *
 * A package's effective source time is the newest of its own sources and <b>its dependencies' effective source
 * times</b> — not their build times. Editing `vellum-client-web/src` therefore ages the client's dist and every
 * dist downstream of it in one pass, so one refusal lists every rebuild instead of surfacing them one container
 * round at a time. It is also the ordering CI produces by construction: each package is built after everything it
 * links, in one job, which is why CI cannot be stale and a working tree can.
 *
 * <p>This over-refuses on a dependant whose emitted output happens not to embed anything from the dependency that
 * moved. That is deliberate, for the engine bundle's reason: the alternative is deciding which `.d.ts` inlined an
 * inferred type from upstream, which cannot be done from mtimes, and the cost of being wrong the other way is a
 * green check against last month's client. Over-refusing costs one `npm run build`.
 *
 * <p>Pure, so the rule can be proven in milliseconds against a described graph rather than by arranging real
 * directories to be stale — the same reason `selectBundles` is pure.
 *
 * @param packages a graph shaped like {@link linkedPackages}'
 * @param wanted   directory names whose dists are consumed
 */
export function staleLinkedDists(packages, wanted) {
  const sourceStamp = (dir, path) => {
    const pkg = packages.get(dir);
    if (!pkg) return { at: 0, path: null };
    // A `file:` cycle is not a thing this repository has; breaking the back edge rather than recursing forever
    // keeps a malformed graph a wrong answer instead of a stack overflow.
    if (path.has(dir)) return pkg.source;
    const next = new Set(path).add(dir);
    let newest = pkg.source;
    for (const link of pkg.links) {
      const upstream = sourceStamp(link, next);
      if (upstream.at > newest.at) newest = upstream;
    }
    return newest;
  };

  const stale = [];
  const seen = new Set();
  const visit = (dir, path) => {
    const pkg = packages.get(dir);
    if (!pkg || seen.has(dir) || path.has(dir)) return;
    const next = new Set(path).add(dir);
    for (const link of pkg.links) visit(link, next);
    seen.add(dir);
    // Absent is not this module's problem, for the same reason the engine bundle's absence is not: a consumer of
    // a dist that was never built says so itself, loudly, with `Cannot find module`.
    if (pkg.distAt === null) return;
    const source = sourceStamp(dir, new Set());
    if (source.at <= pkg.distAt) return;
    stale.push({
      what: `${pkg.name}'s dist`,
      source: source.path,
      hint: `npm --prefix ${pkg.dir} run build`,
    });
  };
  for (const dir of wanted) visit(dir, new Set());
  return stale;
}

/**
 * The stale dists that the packages in `dependants` <b>read</b> — their `file:` dependencies' dists, transitively,
 * and never their own.
 *
 * <p>Own-dist-excluded is the distinction that decides whether this guard is usable. `vellum-client-web`'s own
 * typecheck and test compile from `src` and never look at `dist`, and the five `run-spa-*` tiers rebuild
 * `vellum-example-spa/dist` themselves with `vite build`. Checking a dependant's own dist would refuse all seven
 * of those on an edit they handle correctly, which is the kind of false refusal that gets a guard switched off.
 * What a package cannot rebuild for itself is what it links, and that is exactly what this returns.
 *
 * @param dependants directory names of packages doing the reading — a tier's working directory, an example app
 */
export function staleDependencyDists(packages, dependants) {
  const wanted = [];
  for (const dependant of dependants) {
    for (const link of packages.get(dependant)?.links ?? []) wanted.push(link);
  }
  return staleLinkedDists(packages, wanted);
}

/** {@link staleDependencyDists} against this checkout. */
export function dependencyDistStaleness(dependants, root = REPO_ROOT) {
  return staleDependencyDists(linkedPackages(root), dependants);
}

/**
 * Refuses to continue when a dist these packages read is behind its sources, after the pattern of
 * {@link requireFreshEngineBundle}. For a caller that reports rather than throws — the tier runner does, so that
 * one stale dist fails the checks that read it and not the run — use {@link dependencyDistStaleness} directly.
 */
export function requireFreshDependencyDists(dependants, root = REPO_ROOT) {
  const stale = dependencyDistStaleness(dependants, root);
  if (stale.length === 0) return;
  if (lenient()) {
    for (const s of stale) console.warn(describe(s, "WARN"));
    return;
  }
  throw new Error(
    `${stale.map((s) => describe(s)).join("\n")}\n\n`
      + "A dist this check reads was built before the sources behind it, so a pass here would describe code that "
      + `is not in your working tree. Set ${OVERRIDE}=1 to run anyway.`,
  );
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
