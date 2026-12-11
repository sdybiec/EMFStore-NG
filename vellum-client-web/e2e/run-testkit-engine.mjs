// The testkit on the REAL engine (design ledger, 2026-12-11): runs `vellum-testkit-web`'s engine-backed suite — a
// testkit workspace merging with the transpiled engine, the in-memory server judging commits with the server's own
// rules, the power-cut contract with the real engine rebuilding the base from its journal, a convergence run of an
// app that tags and deletes, and the engine loader — and reports each test as a check.
//
// It lives in this workflow because this is the only one that has both halves the suite needs: the Maven-built
// engine bundle and the npm-installed testkit. The npm-only workflow that runs the testkit's ordinary suite has no
// bundle, and a suite that skipped itself there would report a pass for tests that never ran; this one fails if the
// bundle is missing or older than its sources (the suite's own support file asks `requireFreshEngineBundle`).
//
// The tests themselves stay in vitest, in the testkit, where an app developer reads them as examples. This runner
// adds what every tier here has and vitest alone does not: a published count, checked against what actually ran.
import { spawnSync } from "node:child_process";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { assertDeclaredCount } from "../declared-count.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const TESTKIT = resolve(HERE, "..", "..", "vellum-testkit-web");

const run = spawnSync("npx", ["vitest", "run", "--config", "vitest.engine.config.mjs", "--reporter=json"], {
  cwd: TESTKIT,
  encoding: "utf8",
  maxBuffer: 64 * 1024 * 1024,
});
let report;
try {
  // The reporter prints one JSON document; anything before it is a tool's own chatter.
  report = JSON.parse(run.stdout.slice(run.stdout.indexOf("{")));
} catch {
  console.log(run.stdout);
  console.log(run.stderr);
  console.log("\nFAILED: the testkit's engine suite produced no report — it did not start, which is not a pass");
  process.exit(1);
}

const results = [];
for (const file of report.testResults ?? []) {
  if ((file.assertionResults ?? []).length === 0) {
    // A file that failed to load has no tests to list, and would otherwise vanish from the count.
    results.push({ name: file.name, ok: false, why: file.message ?? "the file did not load" });
  }
  for (const test of file.assertionResults ?? []) {
    results.push({ name: test.fullName, ok: test.status === "passed", why: (test.failureMessages ?? []).join("\n") });
  }
}
for (const r of results) {
  console.log(`${r.ok ? "PASS" : "FAIL"}  ${r.name}${r.ok ? "" : `\n      ${r.why.split("\n").slice(0, 6).join("\n      ")}`}`);
}
const failed = results.filter((r) => !r.ok).length;
const exitCode = failed === 0 && results.length > 0 && report.success === true ? 0 : 1;
console.log(
  exitCode === 0
    ? `\ntestkit on the real engine: ${results.length}/${results.length} checks pass — a testkit workspace merges with\n`
        + "the transpiled engine, the in-memory server refuses what a governed server refuses, and a power cut at\n"
        + "every store write reopens as the state before or after ✓"
    : `\nFAILED: ${failed} of ${results.length} check(s) failed`,
);
assertDeclaredCount(results.length);
process.exit(exitCode);
