/**
 * The tiers CI runs, derived from the workflows that run them.
 *
 * ## What this replaces
 *
 * A hand-copied list. Every gate run recorded in the audit ledger covered WA, WB and WC and nothing else — never
 * stated as a limit, which is why the four TCK contract tiers could break on 2026-09-11 and stay dark through four
 * green gate runs. The list covered the tiers somebody thought of.
 *
 * Deriving it is not a tidiness argument. A second list is wrong in both directions and was: the hand-copied one
 * ran `wa-harness.mjs` with no flags, which CI never runs, and omitted `wa-harness.mjs --selftest-shrink`, which
 * CI does. **A subset maintained by memory drifts toward what was interesting when it was written**, and neither
 * direction announces itself.
 *
 * ## What counts as a tier
 *
 * A workflow step that runs a Node runner. Nothing declares that — it falls out of the resolution, because a step
 * whose command is not ultimately `node something.mjs` is a build or an install. That is the filter, and it is the
 * reason `npm ci` and `npm run build` need no exclusion list: an exclusion list is the second list coming back.
 *
 * Two invocation forms exist in these workflows and both are resolved:
 *
 *   - `node vellum-client-web/torture/wa-harness.mjs --soak` — direct, repo-relative, as `transpiled-engine` runs
 *     parity and WA.
 *   - `npm --prefix vellum-client-web/e2e run test:wb:soak` — through a package script, as `browser-e2e` runs the
 *     browser tiers. The script is resolved in that package's `package.json`, and the working directory is the
 *     package, because that is what npm does and the runners rely on it.
 *
 * ## The floor, and why it is not the same kind of number as a count
 *
 * Each workflow declares a minimum number of tiers it must resolve to. A parse that silently stops matching
 * returns an empty list, and an empty list is a run that passes having done nothing — the failure this whole
 * sequence of work keeps finding. The floor is a bound rather than a count, deliberately: adding a tier to a
 * workflow must not require editing this file, and removing one to nothing must fail.
 */

import { readFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, "..");

/**
 * The workflows that run tiers, and the fewest tiers each may resolve to.
 *
 * Set from what they run today, as a floor and not a target. A workflow that grows tiers needs nothing here; one
 * that loses them all has broken this file's parsing or its own job, and either way the run must not come back
 * green and empty.
 */
export const WORKFLOWS = [
  { name: "transpiled-engine", file: ".github/workflows/transpiled-engine.yml", minimum: 7 },
  { name: "browser-e2e", file: ".github/workflows/browser-e2e.yml", minimum: 15 },
];

/** `node <path> [args]` anywhere in a step's command, block scalar or not. */
const DIRECT = /\bnode\s+([\w./-]+\.mjs)((?:\s+--[\w:-]+)*)/;

/** `npm --prefix <dir> run <script>` and the bare `npm --prefix <dir> test`. */
const SCRIPTED = /\bnpm\s+--prefix\s+([\w./-]+)\s+(?:run\s+([\w:.-]+)|(test))(?:\s|$)/;

/** The `- name:` a step was given, for reporting a failure as a person would name it. */
const STEP = /^\s*-\s*name:\s*(.+?)\s*$/;

/** One resolved tier: what to run, from where, and which workflow step asked for it. */
function tier(workflow, step, script, args, cwd) {
  return {
    workflow,
    step,
    script,
    args,
    cwd,
    /** How this reads on a command line, for a log a person has to scan. */
    label: `${script}${args.length ? " " + args.join(" ") : ""}`,
  };
}

/** A package's `scripts`, for resolving `npm run <name>` without depending on npm being runnable. */
function scriptsOf(packageDir) {
  const path = join(REPO, packageDir, "package.json");
  const parsed = JSON.parse(readFileSync(path, "utf8"));
  return parsed.scripts ?? {};
}

/** The tiers one workflow runs, in the order it runs them. */
export function tiersOf(workflow) {
  const text = readFileSync(join(REPO, workflow.file), "utf8");
  const tiers = [];
  let step = workflow.name;

  for (const raw of text.split("\n")) {
    // A commented-out command is not a step. This file's prose mentions script names, and matching those would
    // invent tiers nothing runs -- the mirror image of missing one, and just as quiet.
    if (raw.trim().startsWith("#")) continue;

    const named = STEP.exec(raw);
    if (named) step = named[1].replace(/^['"]|['"]$/g, "");

    const scripted = SCRIPTED.exec(raw);
    if (scripted) {
      const [, packageDir, named2, bare] = scripted;
      const command = scriptsOf(packageDir)[named2 ?? bare];
      // A step that resolves to something other than a node runner is an install or a build, and is not a tier.
      const direct = command ? DIRECT.exec(command) : null;
      if (direct) {
        tiers.push(tier(workflow.name, step, direct[1], flagsIn(direct[2]), packageDir));
      }
      continue;
    }

    const direct = DIRECT.exec(raw);
    if (direct) {
      tiers.push(tier(workflow.name, step, direct[1], flagsIn(direct[2]), "."));
    }
  }

  if (tiers.length < workflow.minimum) {
    throw new Error(
      `${workflow.file} resolved to ${tiers.length} tier(s), expected at least ${workflow.minimum}. Either the `
        + "workflow lost them or this file stopped parsing it -- and an empty list runs clean, which is the one "
        + "outcome that must never be mistaken for a pass.",
    );
  }
  return tiers;
}

function flagsIn(group) {
  return group.trim().length === 0 ? [] : group.trim().split(/\s+/);
}

/** Every tier CI runs, across every workflow that runs one. */
export function ciTiers(workflows = WORKFLOWS) {
  return workflows.flatMap((workflow) => tiersOf(workflow));
}
