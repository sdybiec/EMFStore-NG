/**
 * Runs every tier CI runs, in CI's order, from CI's own definition of the list.
 *
 *   node vellum-client-web/run-ci-tiers.mjs                      # all 22
 *   node vellum-client-web/run-ci-tiers.mjs --workflow=browser-e2e
 *   node vellum-client-web/run-ci-tiers.mjs --list               # resolve and print, run nothing
 *
 * The list comes from {@link ./ci-tiers.mjs}, which reads the workflow files. Nothing here enumerates tiers, and
 * that is the whole point: the hand-copied list this replaces ran a tier CI does not and skipped one CI does.
 *
 * <h2>Sequential, deliberately</h2>
 * These tiers start real servers on real ports and real Chromium processes. Running them concurrently would make
 * the suite faster and its failures a matter of luck, and **a flaky gate is a gate people learn to re-run** —
 * which is indistinguishable from not having one.
 *
 * <h2>What it does not do</h2>
 * Build. The tiers need the server dist and the transpiled bundle, and the workflows build those in steps this
 * deliberately skips — it resolves only steps that run a Node runner. Running it against a stale bundle is a real
 * mistake, so the parity runners refuse with `STALE` rather than comparing against yesterday's engine, and that
 * refusal surfaces here as a failed tier rather than being smoothed over.
 */

import { spawn } from "node:child_process";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { WORKFLOWS, ciTiers } from "./ci-tiers.mjs";

const REPO = resolve(dirname(fileURLToPath(import.meta.url)), "..");

const args = process.argv.slice(2);
const listOnly = args.includes("--list");
const only = (args.find((a) => a.startsWith("--workflow=")) ?? "").split("=")[1];

const workflows = only ? WORKFLOWS.filter((w) => w.name === only) : WORKFLOWS;
if (only && workflows.length === 0) {
  console.error(`no workflow named "${only}". Known: ${WORKFLOWS.map((w) => w.name).join(", ")}`);
  process.exit(2);
}

const tiers = ciTiers(workflows);

if (listOnly) {
  for (const t of tiers) console.log(`${t.workflow}\t${t.cwd}\t${t.label}`);
  console.log(`\n${tiers.length} tier(s) across ${workflows.length} workflow(s)`);
  process.exit(0);
}

const logs = mkdtempSync(join(tmpdir(), "vellum-tiers-"));
console.log(`running ${tiers.length} tier(s) across ${workflows.length} workflow(s); logs in ${logs}\n`);

/**
 * The line a tier prints to say what it proved — the one worth echoing beside a PASS.
 *
 * Every tier spells its verdict differently, and this is cosmetic: the exit code decides. Worth getting right
 * anyway, because a summary line reading "(no verdict line)" beside a PASS is the thing a person squints at, and
 * squinting at a green run is how the interesting one gets skipped. The conflicts runner says "18/18 pass" and
 * the WA self-test says "…: PASS", neither of which the first version of this matched.
 */
const VERDICT = /(\d+\/\d+ (?:checks|scenarios|fixtures|pairs|pass)[^\n]*|^FAILED[^\n]*|^[^\n]*: PASS[^\n]*)/gm;

function summarise(output) {
  const found = [...output.matchAll(VERDICT)].map((m) => m[1].trim());
  return found.length > 0 ? found[found.length - 1].slice(0, 96) : "(no verdict line)";
}

function run(tier) {
  return new Promise((done) => {
    const child = spawn("node", [tier.script, ...tier.args], {
      cwd: join(REPO, tier.cwd),
      env: process.env,
    });
    let output = "";
    child.stdout.on("data", (d) => { output += d; });
    child.stderr.on("data", (d) => { output += d; });
    child.on("close", (code) => done({ code: code ?? 1, output }));
  });
}

const failed = [];
let index = 0;
for (const tier of tiers) {
  index += 1;
  const started = Date.now();
  const { code, output } = await run(tier);
  const seconds = ((Date.now() - started) / 1000).toFixed(1);
  const logFile = join(logs, `${String(index).padStart(2, "0")}-${tier.label.replace(/[^\w.-]+/g, "_")}.log`);
  writeFileSync(logFile, output);

  const status = code === 0 ? "PASS" : "FAIL";
  console.log(`${status}  ${tier.label.padEnd(46)} ${seconds.padStart(6)}s  ${summarise(output)}`);
  if (code !== 0) failed.push({ tier, logFile });
}

console.log("");
if (failed.length === 0) {
  console.log(`all ${tiers.length} tier(s) pass`);
  process.exit(0);
}

// Name the workflow step, not just the script: that is how the same failure will be labelled in CI, and matching
// the two up by hand is work somebody does under time pressure.
console.log(`${failed.length} of ${tiers.length} tier(s) FAILED:`);
for (const { tier, logFile } of failed) {
  console.log(`  ${tier.label}  (${tier.workflow} / "${tier.step}")\n    ${logFile}`);
}
process.exit(1);
