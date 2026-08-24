/**
 * Node parity harness (ADR 0015 phase 2.8): loads the J2CL-transpiled merge core (see `load-bundle.mjs`), wraps its
 * `vellum.MergeCoreBundle.mergeJson` as the `engine` the browser parity runner expects, replays every golden fixture
 * under `vellum-client-web/parity/merge/`, and asserts exact agreement. Because the transpiled engine runs the *same*
 * `Merger` + `WireCodec` the goldens were generated with, agreement must be exact — any mismatch fails the gate with a
 * non-zero exit.
 *
 *   node vellum-engine-mergecore/parity/run-parity.mjs
 */
import { loadMergeCoreBundle, loadFixtures } from "./load-bundle.mjs";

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

const bundle = loadMergeCoreBundle();
const engine = {
  async merge({ base, local, incoming, policy }) {
    const out = bundle.mergeJson(JSON.stringify(base), JSON.stringify(local), JSON.stringify(incoming), policy);
    return JSON.parse(out);
  },
};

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
