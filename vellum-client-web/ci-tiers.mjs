/**
 * The checks CI runs, derived from the workflows that run them.
 *
 * ## What this replaces
 *
 * A hand-copied list. Every gate run recorded in the audit ledger covered WA, WB and WC and nothing else — never
 * stated as a limit, which is why the four TCK contract tiers could break on 2026-09-11 and stay dark through four
 * green gate runs. The list covered the checks somebody thought of.
 *
 * Deriving it is not a tidiness argument. A second list is wrong in both directions and was: the hand-copied one
 * ran `wa-harness.mjs` with no flags, which CI never runs, and omitted `wa-harness.mjs --selftest-shrink`, which
 * CI does. **A subset maintained by memory drifts toward what was interesting when it was written**, and neither
 * direction announces itself.
 *
 * ## What counts as a check
 *
 * A workflow step that *verifies* something, as opposed to installing, building or publishing. Four kinds exist
 * across the six workflows and all four are resolved:
 *
 *   - `node vellum-client-web/torture/wa-harness.mjs --soak` — a Node runner, direct and repo-relative.
 *   - `npm --prefix vellum-client-web/e2e run test:wb:soak` — a package script. If it resolves to a Node runner it
 *     is run directly; otherwise it is run through npm, in that package, because that is what npm does and the
 *     scripts rely on it.
 *   - `mvn … verify` / `mvn … test` — a Maven check.
 *   - `python3 docs/design/tools/replay-falsifications.py --self-test` — a tool run as a guard.
 *
 * Setup falls out rather than being excluded. `npm ci` names no script; `npm run build` names one that is not a
 * verifying verb; `mvn … package` and `mvn … install` name goals that produce artifacts rather than verdicts.
 * **An exclusion list is the second list coming back wearing the clothes of a filter**, so there is none.
 *
 * <p>The one genuine list here is {@link VERIFYING} — five verbs, not N tiers. A tier added as `test:whatever` is
 * picked up with no edit; only a new *kind* of verb needs one, and a workflow whose checks all vanish trips its
 * floor. That is a much flatter surface than a roster of scripts, and it is still a surface: said plainly rather
 * than dressed up as a derivation.
 *
 * <p>`-DskipTests` deliberately does **not** decide. `mvn -DskipTests -Ptycho verify` is the RCP resolve guard —
 * a real check whose whole point is that a resolve break and a test break are different reds — while
 * `mvn -DskipTests -pl repository-dist -am package` is setup. The goal decides, because the goal is what says
 * whether the step produces a verdict or an artifact.
 *
 * ## The floor, and why it is not the same kind of number as a count
 *
 * Each workflow declares a minimum number of checks it must resolve to. A parse that silently stops matching
 * returns an empty list, and an empty list is a run that passes having done nothing — the failure this whole
 * sequence of work keeps finding. The floor is a bound rather than a count, deliberately: adding a check to a
 * workflow must not require editing this file, and losing them all must fail.
 */

import { readFileSync } from "node:fs";
import { basename, dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, "..");

/**
 * The workflows that run checks, and the fewest each may resolve to.
 *
 * Whether a check can run here is **not** decided per workflow. `supply-chain` alone mixes the full reactor, a
 * check needing a live PostgreSQL, and a Python self-test that runs anywhere — so a per-workflow flag would skip
 * two runnable checks to avoid one that is not, and a per-check roster would be the hand-maintained list this file
 * exists to delete. The requirement is read off the invocation instead; see {@link REQUIREMENTS}.
 */
export const WORKFLOWS = [
  { name: "transpiled-engine", file: ".github/workflows/transpiled-engine.yml", minimum: 7 },
  { name: "browser-e2e", file: ".github/workflows/browser-e2e.yml", minimum: 15 },
  { name: "web-ci", file: ".github/workflows/web-ci.yml", minimum: 16 },
  { name: "starter-template", file: ".github/workflows/starter-template.yml", minimum: 1 },
  { name: "rcp-resolve", file: ".github/workflows/rcp-resolve.yml", minimum: 3 },
  { name: "supply-chain", file: ".github/workflows/supply-chain.yml", minimum: 3 },
];

/**
 * What a check needs beyond a checkout, derived from the command rather than declared beside it.
 *
 * Both entries read a Maven profile whose name already says what it needs — `-Ppostgres-it` wants a PostgreSQL
 * service, `-Ptycho` wants a P2 target platform to resolve against. **The invocation is the honest place for this
 * to live**, because a list of which checks need infrastructure is a list that goes stale exactly when someone
 * adds the next one; a rule that reads the flag cannot.
 *
 * <p>A check with a requirement is resolved, listed and counted like any other, and skipped unless `--all` asks
 * for it. Skipped is reported as skipped: the verification map's own rule is that a skipped check and an absent
 * check must not look alike in a log.
 */
const REQUIREMENTS = [
  { flag: "-Ppostgres-it", needs: "a PostgreSQL service" },
  { flag: "-Ptycho", needs: "a P2 target platform (network)" },
];

/** Script names that verify. Five verbs, not a roster of checks — see the class note on why that distinction. */
const VERIFYING = new Set(["test", "typecheck", "verify", "check", "lint"]);

/** Maven goals that produce a verdict. `package` and `install` produce artifacts and are setup. */
const MAVEN_GOALS = new Set(["verify", "test"]);

const NODE = /^node\s+([\w./-]+\.mjs)((?:\s+--?[\w:-]+)*)/;
const NPM = /^npm\s+--prefix\s+([\w./-]+)\s+(?:run\s+)?([\w:.-]+)/;
const PYTHON = /^python3?\s+([\w./-]+\.py)((?:\s+--?[\w:-]+)*)/;
const MAVEN = /(?:^|\s)mvn\s+(.*)$/;

/** One resolved check: what to run, from where, which workflow step asked for it, and what it needs. */
function check(workflow, step, kind, command, args, cwd) {
  const label = `${command}${args.length ? " " + args.join(" ") : ""}`;
  const requirement = REQUIREMENTS.find((r) => args.includes(r.flag));
  return { workflow, step, kind, command, args, cwd, label, requires: requirement ? requirement.needs : null };
}

/** A package's `scripts`, for resolving `npm run <name>` without depending on npm being runnable. */
function scriptsOf(packageDir) {
  try {
    return JSON.parse(readFileSync(join(REPO, packageDir, "package.json"), "utf8")).scripts ?? {};
  } catch {
    return {};
  }
}

/**
 * Every step's command text, with block scalars reassembled.
 *
 * Necessary rather than fastidious: `rcp-resolve` writes one `mvn` invocation as a folded `run: >` whose goal sits
 * on its own line, so a line-wise reader sees `mvn -B -e -ntp -DskipTests` with no goal at all and quietly decides
 * it is not a check. That is the shape of every failure in this sequence — a reader that finds nothing and says so
 * by saying nothing.
 */
function steps(text) {
  const lines = text.split("\n");
  const found = [];
  let name = null;

  for (let i = 0; i < lines.length; i++) {
    const raw = lines[i];
    if (raw.trim().startsWith("#")) continue;

    const named = /^\s*-\s*name:\s*(.+?)\s*$/.exec(raw);
    if (named) {
      name = named[1].replace(/^['"]|['"]$/g, "");
      continue;
    }

    const run = /^(\s*)run:\s*(\|-?|>-?)?\s*(.*)$/.exec(raw);
    if (!run) continue;
    const [, indent, scalar, inline] = run;

    if (!scalar) {
      found.push({ name: name ?? "(unnamed)", command: inline });
      continue;
    }
    // A block scalar owns every following line indented past the `run:` key itself.
    const body = [];
    for (let j = i + 1; j < lines.length; j++) {
      const next = lines[j];
      if (next.trim() === "") { body.push(""); continue; }
      const lead = next.match(/^\s*/)[0].length;
      if (lead <= indent.length) break;
      body.push(next.trim());
      i = j;
    }
    // `|` keeps each line a separate command; `>` folds them into one.
    const commands = scalar.startsWith("|") ? body : [body.join(" ")];
    for (const command of commands) {
      if (command.trim() !== "" && !command.trim().startsWith("#")) {
        found.push({ name: name ?? "(unnamed)", command: command.trim() });
      }
    }
  }
  return found;
}

/** Classifies one command, or returns null when it builds, installs or publishes rather than verifying. */
function classify(workflow, step, command) {
  // `xvfb-run -a mvn …` is the same check with a display in front of it.
  const bare = command.replace(/^xvfb-run\s+(-a\s+)?/, "").trim();

  const node = NODE.exec(bare);
  if (node) return check(workflow, step, "node", node[1], flagsIn(node[2]), ".");

  const npm = NPM.exec(bare);
  if (npm) {
    const [, packageDir, script] = npm;
    const resolved = scriptsOf(packageDir)[script];
    const inner = resolved ? NODE.exec(resolved.trim()) : null;
    if (inner) return check(workflow, step, "node", inner[1], flagsIn(inner[2]), packageDir);
    if (resolved && VERIFYING.has(script)) {
      return check(workflow, step, "npm", script, [], packageDir);
    }
    return null; // `ci` names no script; `build` names one that does not verify
  }

  const python = PYTHON.exec(bare);
  if (python) return check(workflow, step, "python", python[1], flagsIn(python[2]), ".");

  const maven = MAVEN.exec(bare);
  if (maven) {
    const argv = maven[1].split(/\s+/).filter(Boolean);
    // A goal is a bare token: not a flag, not a flag's value, not a plugin invocation like cyclonedx:makeAggregateBom.
    const goals = argv.filter((a, n) => !a.startsWith("-") && !(argv[n - 1] ?? "").match(/^-(pl|f|P|D)$/));
    if (!goals.some((g) => MAVEN_GOALS.has(g))) return null;
    return check(workflow, step, "maven", "mvn", argv, ".");
  }

  return null;
}

function flagsIn(group) {
  return group.trim().length === 0 ? [] : group.trim().split(/\s+/);
}

/** The checks one workflow runs, in the order it runs them. */
export function tiersOf(workflow) {
  const text = readFileSync(join(REPO, workflow.file), "utf8");
  const found = [];
  for (const { name, command } of steps(text)) {
    // A `&&` chain is several commands sharing a line, and the interesting half is rarely the first.
    for (const part of command.split("&&")) {
      const one = classify(workflow.name, name, part.trim());
      if (one) found.push(one);
    }
  }

  if (found.length < workflow.minimum) {
    throw new Error(
      `${workflow.file} resolved to ${found.length} check(s), expected at least ${workflow.minimum}. Either the `
        + "workflow lost them or this file stopped parsing it -- and an empty list runs clean, which is the one "
        + "outcome that must never be mistaken for a pass.",
    );
  }
  return found;
}

/** Every check CI runs, across every workflow that runs one. */
export function ciTiers(workflows = WORKFLOWS) {
  return workflows.flatMap((workflow) => tiersOf(workflow));
}

/** The checks that need nothing beyond a checkout — what a local run does unless asked for more. */
export function runnableHere(tiers = ciTiers()) {
  return tiers.filter((t) => t.requires === null);
}
