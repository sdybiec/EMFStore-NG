/**
 * Shared loader for the J2CL-transpiled merge core (ADR 0015 phase 2). It evaluates the `BUNDLE_JAR` output — the goog
 * bootstrap + JRE-emulation + app bundles, produced by `mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package`
 * — in a Node `vm` context and returns the raw `vellum.MergeCoreBundle` object (`mergeJson` / `maxSeverity`). Both the
 * direct parity harness (`run-parity.mjs`) and the worker-runtime harness (`run-parity-worker.mjs`) build on this, so
 * the "load the real transpiled engine" logic lives in one place.
 */
import { readFileSync, readdirSync, existsSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import vm from "node:vm";

const here = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(here, "..", "..");
const bundleDir = resolve(repoRoot, "vellum-engine-mergecore/target/vellum-engine-mergecore-0.1.0-SNAPSHOT");
const fixturesDir = resolve(repoRoot, "vellum-client-web/parity/merge");

/** Orders the bundle files: goog bootstrap first, then the JRE emulation, then the app closure. */
function rank(file) {
  if (file.includes("bootstrap")) return 0;
  if (file.includes("-jre-")) return 1;
  return 2;
}

/**
 * Loads the transpiled bundle and returns the raw `MergeCoreBundle` (with `mergeJson` / `maxSeverity`). Throws a
 * build-hint error if the bundle is not present — run the Maven package first (`target/` is git-ignored).
 */
export function loadMergeCoreBundle() {
  if (!existsSync(bundleDir)) {
    throw new Error(
      `transpiled bundle not found at ${bundleDir}\n` +
        "build it first:  mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package",
    );
  }
  const sandbox = {
    // Closure's uncompiled bootstrap: identity eval-prefilter, no debug loader / deps fetch (no DOM in Node).
    CLOSURE_EVAL_PREFILTER: (s) => s,
    CLOSURE_NO_DEPS: true,
    CLOSURE_UNCOMPILED_DEFINES: { "goog.ENABLE_DEBUG_LOADER": false },
    Math, Date, JSON, Object, Array, String, Number, Boolean,
    Error, TypeError, RangeError, isNaN, isFinite, parseInt, parseFloat,
    Symbol, Map, Set, WeakMap, RegExp, console,
  };
  sandbox.globalThis = sandbox;
  sandbox.self = sandbox;
  sandbox.window = sandbox;
  vm.createContext(sandbox);

  const bundles = readdirSync(bundleDir)
    .filter((f) => f.endsWith(".bundle.js"))
    .sort((a, b) => rank(a) - rank(b));
  for (const file of bundles) {
    vm.runInContext(readFileSync(join(bundleDir, file), "utf8"), sandbox, { filename: file });
  }

  const bundle = vm.runInContext("goog.module.get('vellum.MergeCoreBundle')", sandbox);
  if (!bundle || typeof bundle.mergeJson !== "function" || typeof bundle.maxSeverity !== "function") {
    throw new Error("vellum.MergeCoreBundle not found (or wrong shape) in the transpiled bundle");
  }
  return bundle;
}

/** Loads the committed golden fixtures under `vellum-client-web/parity/merge/`, sorted by name. */
export function loadFixtures() {
  return readdirSync(fixturesDir)
    .filter((f) => f.endsWith(".json"))
    .sort()
    .map((f) => JSON.parse(readFileSync(join(fixturesDir, f), "utf8")));
}
