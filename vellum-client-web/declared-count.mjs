/**
 * The browser tiers check the number the verification map publishes about them.
 *
 * ## Why the runners' own floors cannot do this job
 *
 * Every tier already carries a `MINIMUM`, and each one is deliberately a *floor* — "adding checks never breaks the
 * guard; removing them has to be deliberate enough to edit this line". That is the right shape for what a floor is
 * for, and it is the wrong shape for what the map claims. The map says a tier runs 42 checks. The floor says it
 * runs at least 42. Those are different statements, and today four tiers prove they are: blob's floor is 8 against
 * 9 checks, endpoint's 30 against 33, gateway's 24 against 27, realtime's 10 against 11.
 *
 * So a guard that compared the map against the floors would be asserting something false about four tiers and
 * nothing at all about the rest. **A floor is a bound; a published count is a measurement. Neither substitutes
 * for the other, and the failure of the substitution is silent** — which is exactly how the map came to say 43 for
 * a browser-storage soak that had run 55 since the tiers widened to eleven operation families.
 *
 * ## Where the real number lives
 *
 * Only here, at the end of a run. `checks.length` is not knowable from the source without evaluating it, which is
 * why this is a runtime assertion in the runner rather than a scan in the Java suite. `BrowserTierCountsTest`
 * makes the neighbouring structural claim — that every declared tier has a runner which calls this — because a
 * runtime check nobody invokes is not a check.
 *
 * ## The key is derived, never passed
 *
 * The invocation is read from `process.argv`: the script's basename plus the flags it was actually given. A runner
 * that named its own row would be a third copy of the same string, free to drift from both the file name and the
 * table. Deriving it means a tier invoked in a way the map does not describe has no row and fails loudly, which is
 * the case worth catching — `--soak` changes what runs, and a soak whose row nobody wrote is a soak nobody counts.
 *
 * ## What a failure here means
 *
 * Usually that checks were added and the map was not updated, which is the point: the document that publishes a
 * count is downstream of the run that produces it. Update the row. Consider separately whether the tier's floor
 * should move with it — it usually should, and the floor going stale is how the browser-storage tier's soak spent three widenings
 * satisfied by a run missing nine of its clauses.
 */

import { readFileSync } from "node:fs";
import { basename, dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const MAP = resolve(here, "..", "docs", "design", "verification-map.md");

/** The flags that change what a tier runs, so an invocation carrying one needs its own row. */
const COUNTED_FLAGS = ["--soak"];

/**
 * The table this reads. Rows look like `| browser-storage soak | \`run-browser-storage.mjs --soak\` | 55 checks |`, and the second cell is
 * the key: a bare invocation, backticked, matched on basename so a row may spell a path.
 *
 * <p>The count cell may say more after its unit — the multi-process tier's says `22 checks, 3 Chromium processes`, which is the kind of
 * detail a reader wants and a parser should step over. What it may NOT do is lead with something else: the parity
 * row's `32 merge-parity fixtures ×4 + 18 checks` is deliberately not matched, since the number that matters there
 * is the corpus and `ParityCorpusCountTest` owns it. The anchor at the start of the cell is what keeps this from
 * quietly adopting the 18.
 */
const ROW = /^\|([^|]*)\|\s*`([^`]+)`\s*\|\s*(\d+)\s+(checks|scenarios)\b[^|]*\|/;

/** The invocation actually running, as the table spells it: basename plus the counted flags that were passed. */
export function invocation(argv = process.argv) {
  const script = basename(argv[1] ?? "");
  const flags = COUNTED_FLAGS.filter((f) => argv.includes(f));
  return [script, ...flags].join(" ");
}

/** Every declared row, keyed by invocation. Duplicate keys are an error: two rows cannot both be the count. */
export function declaredCounts(mapText = readFileSync(MAP, "utf8")) {
  const counts = new Map();
  const duplicates = [];
  for (const line of mapText.split("\n")) {
    const m = ROW.exec(line.trim());
    if (!m) continue;
    const key = invocationOf(m[2]);
    // This mechanism is the Node runners'. The Maven and npm-script tiers in the same table are counted by other
    // means, and silently adopting them here would have this claim to guard them while nothing invoked it.
    if (!key.split(" ")[0].endsWith(".mjs")) continue;
    if (counts.has(key)) duplicates.push(key);
    counts.set(key, { tier: m[1].trim(), count: Number(m[3]), unit: m[4] });
  }
  if (duplicates.length > 0) {
    throw new Error(
      `${MAP} declares ${duplicates.join(", ")} more than once. Two rows for one invocation means the map has two `
        + "answers to the same question, and whichever a reader finds first wins -- delete one.",
    );
  }
  return counts;
}

function invocationOf(cell) {
  const [command, ...rest] = cell.trim().split(/\s+/);
  return [basename(command), ...rest.filter((f) => COUNTED_FLAGS.includes(f))].join(" ");
}

/**
 * Fail the run if the map's published count for this invocation is not what just ran.
 *
 * @param {number} actual the number of checks or scenarios this run performed
 * @returns {void}
 */
export function assertDeclaredCount(actual) {
  const key = invocation();
  const counts = declaredCounts();
  const declared = counts.get(key);

  if (!declared) {
    const known = [...counts.keys()].sort().join(", ");
    console.log(
      `\nFAILED: ${MAP} publishes no count for \`${key}\`, so this tier runs unrecorded. Known invocations: `
        + `${known}. A tier with no row is a tier whose size nobody states, which is the condition the map exists `
        + "to end -- add a row rather than deleting this call.",
    );
    process.exit(1);
  }

  if (declared.count !== actual) {
    console.log(
      `\nFAILED: ${MAP} says \`${key}\` runs ${declared.count} ${declared.unit} and it ran ${actual}. The map is `
        + "downstream of the run: if checks were added, update the row (and consider whether this tier's MINIMUM "
        + "floor should move with them -- a floor left behind is satisfied by a run missing its new clauses). If "
        + "checks VANISHED, the floor is the thing to look at first.",
    );
    process.exit(1);
  }
}
