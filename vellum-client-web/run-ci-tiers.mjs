/**
 * Runs every check CI runs, in CI's order, from CI's own definition of the list.
 *
 *   node vellum-client-web/run-ci-tiers.mjs                       # the 45 that need nothing but a checkout
 *   node vellum-client-web/run-ci-tiers.mjs --all                 # + the 3 needing Postgres or a P2 platform
 *   node vellum-client-web/run-ci-tiers.mjs --workflow=browser   # one job of ci.yml
 *   node vellum-client-web/run-ci-tiers.mjs --list                # resolve and print, run nothing
 *
 * The list comes from {@link ./ci-tiers.mjs}, which reads the jobs of `.github/workflows/ci.yml`. Nothing here enumerates checks,
 * and that is the whole point: the hand-copied list this replaces ran a tier CI does not and skipped one CI does.
 *
 * <h2>Sequential, deliberately</h2>
 * These checks start real servers on real ports and real Chromium processes. Running them concurrently would make
 * the suite faster and its failures a matter of luck, and **a flaky gate is a gate people learn to re-run** —
 * which is indistinguishable from not having one.
 *
 * <h2>Skipped is printed, not dropped</h2>
 * Three checks need a PostgreSQL service or a P2 target platform, and the default run skips them — after printing
 * a SKIP line for each naming what it wanted, and saying so again in the summary. The verification map's opening
 * rule is that a skipped check and an absent check must not look alike, and a runner that quietly shrank its own
 * scope would be the exact failure this tool was built to end.
 *
 * <h2>What it does not do</h2>
 * Build. The browser tiers need the server dist and the transpiled bundle, and the workflows build those in steps
 * that produce artifacts rather than verdicts — so they are setup, and this runs checks. Running against a stale
 * bundle is a real mistake, so the parity runners refuse with `STALE` rather than comparing against yesterday's
 * engine, and that refusal surfaces here as a failed check rather than being smoothed over.
 *
 * <p>It also does not install: `npm ci` is setup too, so a package whose `node_modules` is missing fails here
 * rather than being silently provisioned. That is the honest direction — a gate that installs is a gate that can
 * pass against dependencies CI would never have resolved.
 *
 * <p>The same argument says this runner has to be the one to <b>check</b> the built `dist/` of every
 * `file:`-linked package, which is why {@link #staleDists} is here. CI builds each package in the step before the
 * one that links it, so CI's dists cannot be stale and nothing in a workflow file looks; the runner is the only
 * place a tier and the artifact it reads meet without a build in between. See
 * {@link ../../vellum-engine-mergecore/parity/freshness.mjs} for the rule and why it propagates along the links.
 */

import { spawn } from "node:child_process";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { WORKFLOWS, ciTiers, envFor, partitionByAvailability } from "./ci-tiers.mjs";
import { OVERRIDE, dependencyDistStaleness, describe, lenient }
  from "../vellum-engine-mergecore/parity/freshness.mjs";

const REPO = resolve(dirname(fileURLToPath(import.meta.url)), "..");

const args = process.argv.slice(2);
const listOnly = args.includes("--list");
const everything = args.includes("--all");
const only = (args.find((a) => a.startsWith("--workflow=")) ?? "").split("=")[1];

const workflows = only ? WORKFLOWS.filter((w) => w.name === only) : WORKFLOWS;
if (only && workflows.length === 0) {
  console.error(`no job named "${only}". Known: ${WORKFLOWS.map((w) => w.name).join(", ")}`);
  process.exit(2);
}

const resolved = ciTiers(workflows);
// A skip is earned by a probe, never by reasoning about what a machine probably has. Two of the three checks this
// used to skip on that reasoning turned out to run here perfectly well, unrun for a fortnight on nothing but an
// assumption -- so availability is now measured, and --all runs even what the probe says is missing.
const probed = await partitionByAvailability(resolved);
const tiers = everything ? resolved : probed.run;
const skipped = everything ? [] : probed.skip;

if (listOnly) {
  for (const t of resolved) {
    const want = t.requires ? `\t[wants ${t.requires.needs}]` : "";
    const keys = Object.keys(t.env ?? {});
    const carries = keys.length ? `\t[env ${keys.join(",")}]` : "";
    const unresolved = (t.wantsEnv ?? []).length ? `\t[env unresolved ${t.wantsEnv.join(",")}]` : "";
    console.log(`${t.workflow}\t${t.kind}\t${t.cwd}\t${t.label}${want}${carries}${unresolved}`);
  }
  console.log(`\n${resolved.length} check(s) across ${workflows.length} job(s); `
    + `${skipped.length} skipped — probed for, not found`);
  process.exit(0);
}

const logs = mkdtempSync(join(tmpdir(), "vellum-tiers-"));
console.log(`running ${tiers.length} of ${resolved.length} check(s) across ${workflows.length} job(s); `
  + `logs in ${logs}`);
for (const t of skipped) {
  console.log(`SKIP  ${t.label.slice(0, 46).padEnd(46)}         probed for ${t.requires.needs}, not found`);
}
console.log("");

/**
 * The line a tier prints to say what it proved — the one worth echoing beside a PASS.
 *
 * Every tier spells its verdict differently, and this is cosmetic: the exit code decides. Worth getting right
 * anyway, because a summary line reading "(no verdict line)" beside a PASS is the thing a person squints at, and
 * squinting at a green run is how the interesting one gets skipped. The conflicts runner says "18/18 pass" and
 * the engine-soak self-test says "…: PASS", neither of which the first version of this matched.
 */
const VERDICT = /(\d+\/\d+ (?:checks|scenarios|fixtures|pairs|pass)[^\n]*|^FAILED[^\n]*|^STALE:[^\n]*|^[^\n]*: PASS[^\n]*)/gm;

function summarise(output) {
  const found = [...output.matchAll(VERDICT)].map((m) => m[1].trim());
  return found.length > 0 ? found[found.length - 1].slice(0, 96) : "(no verdict line)";
}

/**
 * The argv a kind is actually invoked with. npm scripts go through npm because that is how CI runs them.
 *
 * The wrapper goes back on the front. `xvfb-run` is stripped during classification so the Maven goal underneath
 * can be read, and a check run without it is a different check: the SWTBot tier passes 76 tests under a display
 * and dies at error code 13 without one, after its headless bundles have already gone green.
 */
function argvFor(tier) {
  const [bin, argv] = bareArgvFor(tier);
  return tier.wrapper.length > 0 ? [tier.wrapper[0], [...tier.wrapper.slice(1), bin, ...argv]] : [bin, argv];
}

function bareArgvFor(tier) {
  switch (tier.kind) {
    case "node": return ["node", [tier.command, ...tier.args]];
    case "python": return ["python3", [tier.command, ...tier.args]];
    // No javac, no classpath: `java Foo.java` compiles in memory and runs, which is why the gate can be a
    // program on every machine that can build this project.
    case "java": return ["java", [tier.command, ...tier.args]];
    case "maven": return ["mvn", tier.args];
    case "npm": return ["npm", ["run", tier.command]];
    default: throw new Error(`unknown check kind: ${tier.kind}`);
  }
}

/**
 * The refusal a tier gets instead of a run, when a `dist/` it reads is older than the sources behind it.
 *
 * <p>Checked at the tier's turn rather than once up front, because a dist can be rebuilt *during* a sweep: the
 * browser harnesses run `tsc` in `vellum-client-web` as part of building their page assets, and browser-e2e comes
 * before web-ci. A tier that reads a dist a previous tier freshened is reading current output, and refusing it
 * would be a refusal about the state of the tree twenty minutes ago.
 *
 * <p>It fails the tier rather than the run, which is the same treatment the engine-bundle and server-dist
 * refusals get here: the sweep goes on, and the summary names exactly the checks whose result would have been
 * about code that is not in the tree.
 */
const warnedStale = new Set();

function staleDists(tier) {
  const stale = dependencyDistStaleness([tier.cwd]);
  if (stale.length === 0) return null;
  if (lenient()) {
    // One warning per stale dist, not per tier that reads it: sixteen copies of the same three lines is how a
    // warning stops being read.
    for (const rendered of stale.map((s) => describe(s, "WARN"))) {
      if (warnedStale.has(rendered)) continue;
      warnedStale.add(rendered);
      console.log(rendered);
    }
    return null;
  }
  return `${stale.map((s) => describe(s)).join("\n")}\n\n`
    + `(set ${OVERRIDE}=1 to run anyway — this check would not reflect your working tree)`;
}

function run(tier) {
  const stale = staleDists(tier);
  if (stale) return Promise.resolve({ code: 1, output: stale });
  return new Promise((done) => {
    const [bin, argv] = argvFor(tier);
    const child = spawn(bin, argv, {
      cwd: join(REPO, tier.cwd),
      env: envFor(tier),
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
  const name = `${tier.workflow}-${tier.cwd}-${tier.label}`.replace(/[^\w.-]+/g, "_").slice(0, 90);
  const logFile = join(logs, `${String(index).padStart(2, "0")}-${name}.log`);
  writeFileSync(logFile, output);

  const status = code === 0 ? "PASS" : "FAIL";
  const shown = (tier.kind === "npm" ? `${tier.cwd}: ${tier.command}` : tier.label).slice(0, 46);
  console.log(`${status}  ${shown.padEnd(46)} ${seconds.padStart(6)}s  ${summarise(output)}`);
  if (code !== 0) failed.push({ tier, logFile });
}

console.log("");
const tail = skipped.length === 0 ? "" : `; ${skipped.length} skipped after probing`;
if (failed.length === 0) {
  console.log(`all ${tiers.length} check(s) pass${tail}`);
  process.exit(0);
}

// Name the workflow step, not just the script: that is how the same failure will be labelled in CI, and matching
// the two up by hand is work somebody does under time pressure.
console.log(`${failed.length} of ${tiers.length} check(s) FAILED${tail}:`);
for (const { tier, logFile } of failed) {
  console.log(`  ${tier.label}  (${tier.workflow} / "${tier.step}")\n    ${logFile}`);
}
process.exit(1);
