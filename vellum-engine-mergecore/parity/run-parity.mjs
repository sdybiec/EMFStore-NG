/**
 * Node parity harness (ADR 0015 phase 2.8): loads the J2CL-transpiled merge core (`BUNDLE_JAR` output — the goog
 * bootstrap + JRE + app bundles) into a `vm` context, wraps its `vellum.MergeCoreBundle.mergeJson` as the `engine`
 * the browser parity runner expects, replays every golden fixture under `vellum-client-web/parity/merge/`, and asserts
 * exact agreement. Because the transpiled engine runs the *same* `Merger` + `WireCodec` the goldens were generated
 * with, agreement must be exact — any mismatch fails the gate with a non-zero exit.
 *
 *   node vellum-engine-mergecore/parity/run-parity.mjs
 */
import { readFileSync, readdirSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import vm from "node:vm";

// The comparison logic is inlined (not imported from `vellum-client-web/dist`, which is git-ignored) so this harness
// runs from a fresh checkout with no TS build. It mirrors `vellum-client-web/src/parity/runner.ts` exactly.
async function runMergeParity(engine, fixtures) {
  const results = [];
  for (const fixture of fixtures) {
    const output = await engine.merge({
      base: fixture.base,
      local: fixture.local,
      incoming: fixture.incoming,
      policy: fixture.policy,
    });
    const mismatches = [];
    if (output.status !== fixture.expected.status) mismatches.push("status");
    if (output.decisionCount !== fixture.expected.decisionCount) mismatches.push("decisionCount");
    if (!jsonEqual(output.mergedProject, fixture.expected.mergedProject)) mismatches.push("mergedProject");
    if (!jsonEqual(output.mergedPending, fixture.expected.mergedPending)) mismatches.push("mergedPending");
    results.push({ name: fixture.name, ok: mismatches.length === 0, mismatches });
  }
  return results;
}

function assertParity(results) {
  const failed = results.filter((r) => !r.ok);
  if (failed.length > 0) {
    const detail = failed.map((r) => `${r.name} (${r.mismatches.join(", ")})`).join("; ");
    throw new Error(`merge parity gate failed for ${failed.length}/${results.length} fixtures: ${detail}`);
  }
}

function jsonEqual(a, b) {
  if (a === b) return true;
  if (a === null || b === null || typeof a !== typeof b) return false;
  if (Array.isArray(a) || Array.isArray(b)) {
    if (!Array.isArray(a) || !Array.isArray(b) || a.length !== b.length) return false;
    return a.every((item, i) => jsonEqual(item, b[i]));
  }
  if (typeof a === "object") {
    const keys = Object.keys(a);
    if (keys.length !== Object.keys(b).length) return false;
    return keys.every((k) => Object.prototype.hasOwnProperty.call(b, k) && jsonEqual(a[k], b[k]));
  }
  return false;
}

const here = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(here, "..", "..");
const bundleDir = resolve(
  repoRoot,
  "vellum-engine-mergecore/target/vellum-engine-mergecore-0.1.0-SNAPSHOT",
);
const fixturesDir = resolve(repoRoot, "vellum-client-web/parity/merge");

function loadTranspiledEngine() {
  const sandbox = {
    // Closure's uncompiled bootstrap: identity eval-prefilter, no debug loader / deps fetch (no DOM in Node).
    CLOSURE_EVAL_PREFILTER: (s) => s,
    CLOSURE_NO_DEPS: true,
    CLOSURE_UNCOMPILED_DEFINES: { "goog.ENABLE_DEBUG_LOADER": false },
    Math,
    Date,
    JSON,
    Object,
    Array,
    String,
    Number,
    Boolean,
    Error,
    TypeError,
    RangeError,
    isNaN,
    isFinite,
    parseInt,
    parseFloat,
    Symbol,
    Map,
    Set,
    WeakMap,
    RegExp,
    console,
  };
  sandbox.globalThis = sandbox;
  sandbox.self = sandbox;
  sandbox.window = sandbox;
  vm.createContext(sandbox);

  // Order matters: goog bootstrap first, then the JRE emulation, then the app closure.
  const bundles = readdirSync(bundleDir)
    .filter((f) => f.endsWith(".bundle.js"))
    .sort((a, b) => rank(a) - rank(b));
  for (const file of bundles) {
    const code = readFileSync(join(bundleDir, file), "utf8");
    vm.runInContext(code, sandbox, { filename: file });
  }

  const MergeCoreBundle = vm.runInContext(
    "goog.module.get('vellum.MergeCoreBundle')",
    sandbox,
  );
  if (!MergeCoreBundle || typeof MergeCoreBundle.mergeJson !== "function") {
    throw new Error("vellum.MergeCoreBundle.mergeJson not found in the transpiled bundle");
  }
  return {
    async merge({ base, local, incoming, policy }) {
      const out = MergeCoreBundle.mergeJson(
        JSON.stringify(base),
        JSON.stringify(local),
        JSON.stringify(incoming),
        policy,
      );
      return JSON.parse(out);
    },
  };
}

function rank(file) {
  if (file.includes("bootstrap")) return 0;
  if (file.includes("-jre-")) return 1;
  return 2;
}

function loadFixtures() {
  return readdirSync(fixturesDir)
    .filter((f) => f.endsWith(".json"))
    .sort()
    .map((f) => JSON.parse(readFileSync(join(fixturesDir, f), "utf8")));
}

const engine = loadTranspiledEngine();
const fixtures = loadFixtures();
const results = await runMergeParity(engine, fixtures);
for (const r of results) {
  console.log(`${r.ok ? "PASS" : "FAIL"}  ${r.name}${r.ok ? "" : "  (" + r.mismatches.join(", ") + ")"}`);
}
try {
  assertParity(results);
  console.log(`\nmerge parity gate: ${results.length}/${results.length} fixtures agree with the Java goldens ✓`);
} catch (e) {
  console.error("\n" + e.message);
  process.exit(1);
}
