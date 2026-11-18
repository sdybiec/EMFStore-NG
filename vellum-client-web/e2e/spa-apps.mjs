/**
 * The three example apps the SPA tiers drive, and the one place that prepares them: React (`vellum-example-spa`), Svelte
 * (`vellum-example-spa-svelte`) and Vue (`vellum-example-spa-vue`).
 *
 * <p>Every SPA tier ran against the React app alone, so the Svelte and Vue apps had no real-browser coverage, and the
 * defects later found in all three (an editor that never pulled a remote commit, a Forget that deleted nothing) were
 * found in React and fixed in the other two blind. Each tier now runs its scenario once per app. The apps are ports of
 * one another and share the labels the tiers touch (the login form, the project list, the editor, the "● open" stream
 * badge, "Also here", each catalog row's "Forget <project>" title), except where noted in {@link APPS}.
 */
import { spawnSync } from "node:child_process";
import { existsSync, readdirSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { requirePrereqs } from "./harness.mjs";

// Exit 2 for a genuine "prerequisite absent" skip, matching `harness.mjs`'s convention. A human running
// this by hand reads the SKIP: line and does not look at the code; CI reads only the code, and a skip there
// means the workflow's build steps did not produce what they claim to — which must not read as a pass.
const SKIP = 2;
const REPO = resolve(dirname(fileURLToPath(import.meta.url)), "../..");

/**
 * The three apps, and the labels in which they differ. The React app confirms with "Confirm — …" and calls its reset
 * "Reset…"; the Svelte and Vue ports confirm with "Really …?" and call it "Factory reset".
 */
export const APPS = [
  { label: "React", dir: "vellum-example-spa",
    forgetAll: ["Forget all", /Confirm — forget all/], reset: ["Reset…", /Confirm — factory reset/] },
  { label: "Svelte", dir: "vellum-example-spa-svelte",
    forgetAll: ["Forget all", /Really forget all/], reset: ["Factory reset", /Really factory-reset/] },
  { label: "Vue", dir: "vellum-example-spa-vue",
    forgetAll: ["Forget all", /Really forget all/], reset: ["Factory reset", /Really factory-reset/] },
].map((app) => ({ ...app, path: join(REPO, app.dir), dist: join(REPO, app.dir, "dist") }));

function skip(msg) {
  console.log(`SKIP: ${msg}`);
  process.exit(SKIP);
}

/**
 * Checks the shared prerequisites, then builds each app (`vite build`, which stages the transpiled engine bundles into
 * `dist/engine/`). Exits the process on anything missing, so a runner can call it at top level and carry on.
 *
 * @param {object} [options]
 * @param {"skip" | "fail"} [options.noEngine] what an app build with no `dist/engine/` bundles means. The offline-editor
 *   tier has always failed on it (the engine was not staged, a build defect); the others skip.
 * @returns {typeof APPS}
 */
export function prepareApps({ noEngine = "skip" } = {}) {
  // Shared with every other live tier: presence of a JDK, the server dist and the transpiled engine — and,
  // the part these runners never had, a FRESHNESS check that fails when an artifact is older than the
  // sources it was built from. Rolling their own existence checks meant a stale dist was used in silence.
  requirePrereqs({ reads: APPS.map((app) => app.path) });
  for (const app of APPS) {
    if (!existsSync(join(app.path, "node_modules"))) skip(`${app.dir} deps not installed — run \`npm --prefix ${app.dir} install\``);
  }
  for (const app of APPS) {
    console.log(`building ${app.dir} (vite build)…`);
    const build = spawnSync("npm", ["run", "build"], { cwd: app.path, encoding: "utf8" });
    if (build.status !== 0) {
      console.log(build.stdout ?? "", build.stderr ?? "");
      // Not a skip: a build that FAILS is a defect, not an absent prerequisite, and exiting 0 on it reported
      // success for a tier that never ran.
      console.log(`FAILED: ${app.dir} did not build`);
      process.exit(1);
    }
    if (!existsSync(join(app.dist, "engine")) || readdirSync(join(app.dist, "engine")).length === 0) {
      const msg = `${app.dir}'s build produced no dist/engine/ bundles — the engine was not staged`;
      if (noEngine === "fail") {
        console.log(`FAILED: ${msg}`);
        process.exit(1);
      }
      skip(msg);
    }
  }
  return APPS;
}

const escapeRegExp = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

/**
 * `version` as a whole word, optionally after `prefix` ("latest", "base"), with the prefix a whole word too: for `v1`,
 * not "base v11", not "database v1". Shared by every SPA tier that reads a version off the page, because each tier
 * wrote its own and each left a different side open: the two-client tier matched substrings, the server-UI tier left
 * "base" unbounded on the left, and the conflict tier's wait had no bound after the version. A version that is not a
 * string (a scenario that failed before reading one) matches nothing.
 */
export function versionWord(version, prefix = "") {
  if (typeof version !== "string") return /(?!)/;
  return new RegExp((prefix ? `\\b${escapeRegExp(prefix)}\\s+` : "\\b") + escapeRegExp(version) + "\\b");
}

/**
 * Runs `scenario(app)` for each app in turn and returns `{ [label]: result }`. One app's failure is recorded as
 * `{ error }` rather than thrown, so the other apps still run and every check still prints.
 */
export async function forEachApp(apps, scenario) {
  const results = {};
  for (const app of apps) {
    results[app.label] = await scenario(app).catch((error) => ({ error: String(error?.stack ?? error) }));
  }
  return results;
}
