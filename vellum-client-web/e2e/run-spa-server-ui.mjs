/**
 * The **server-serves-the-UI** exercise (ADR 0015 phase 5) — the packaged web-tech desktop model — run against each of
 * the three example apps: React (`vellum-example-spa`), Svelte (`vellum-example-spa-svelte`) and Vue
 * (`vellum-example-spa-vue`). For each, the real Vellum server serves the built app at {@code /} off its own origin
 * ({@code VELLUM_UI_DIR} → {@link StaticSite}), so UI and API share one origin with no proxy and no CORS. In real
 * Chromium it loads the app from the server origin, logs in (the server field defaults to that same origin), edits a
 * string attribute and commits, asserting the live server head advanced with the edited value. That proves the whole
 * same-origin path the desktop relies on: the server's static-UI fallback serving the app and its ~4MB engine bundles,
 * and the offline engine booting same-origin (OPFS in a secure context), none of which a {@code file://} load allows.
 *
 * <p>Then the three ways an app deletes local data: Forget on the project open in the editor, Forget all and Reset,
 * each with edits pending, each judged by reopening the projects. The Svelte and Vue apps joined this tier when they
 * were given the same forget routing as the React app; until then they had no real-browser tier at all.
 *
 *   node vellum-client-web/e2e/run-spa-server-ui.mjs
 *
 * Same prerequisites as `run-spa-live.mjs` (a JDK; the server dist; the transpiled engine bundle; Playwright's
 * Chromium), plus each app's installed node_modules. Self-skips (exit 2) if any are absent.
 */
import { spawnSync } from "node:child_process";
import { existsSync, readdirSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";
import { requirePrereqs, resolveHeadlessShell, startServer } from "./harness.mjs";
import { VellumClient } from "../dist/index.js";
import { assertDeclaredCount } from "../declared-count.mjs";

// Exit 2 for a genuine "prerequisite absent" skip, matching `harness.mjs`'s convention. A human running
// this by hand reads the SKIP: line and does not look at the code; CI reads only the code, and a skip there
// means the workflow's build steps did not produce what they claim to — which must not read as a pass.
const SKIP = 2;
const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, "../..");

/**
 * The three apps, and the labels in which they differ. The React app confirms with "Confirm — …" and calls its reset
 * "Reset…"; the Svelte and Vue ports confirm with "Really …?" and call it "Factory reset". Everything else the scenario
 * touches is shared: the login form, the project list, the editor, and each catalog row's "Forget <project>" title.
 */
const APPS = [
  { label: "React", dir: "vellum-example-spa",
    forgetAll: ["Forget all", /Confirm — forget all/], reset: ["Reset…", /Confirm — factory reset/] },
  { label: "Svelte", dir: "vellum-example-spa-svelte",
    forgetAll: ["Forget all", /Really forget all/], reset: ["Factory reset", /Really factory-reset/] },
  { label: "Vue", dir: "vellum-example-spa-vue",
    forgetAll: ["Forget all", /Really forget all/], reset: ["Factory reset", /Really factory-reset/] },
].map((app) => ({ ...app, path: join(REPO, app.dir) }));

function skip(msg) {
  console.log(`SKIP: ${msg}`);
  process.exit(SKIP);
}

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
  if (!existsSync(join(app.path, "dist", "engine")) || readdirSync(join(app.path, "dist", "engine")).length === 0) {
    skip(`${app.dir}'s build produced no dist/engine/ bundles`);
  }
}

const BASE = {
  elements: [
    {
      id: "book",
      type: "Book",
      attributes: { title: { k: "s", v: "orig" } },
      references: {},
      maps: {},
      featureMaps: {},
      multiAttributes: {},
    },
  ],
};
const PROJECT = "spa-server-ui";
// A second project for Forget all and Reset, so each forgets one project open in the editor (through its binding) and
// one stored but closed (through the admin, on its own branch). Its name must not contain PROJECT's: Playwright
// matches accessible names by substring, so "spa-server-ui-2" would also match PROJECT's buttons.
const SECOND = "spa-second-project";
const BRANCH = "trunk"; // the server's default branch (Branch.DEFAULT), where a shared project lands

/** One app's whole scenario, against a fresh server serving that app's build. */
async function runApp(browser, app) {
  // The server serves the built app at "/" (VELLUM_UI_DIR) and turns on the realtime features the desktop enables:
  // version-event SSE (auto-update) + the "also here" presence WebSocket (which needs the auto-selected Jetty
  // provider). This mirrors `desktopConfigFromResources` — the packaged-desktop model, one origin for UI + API.
  const server = await startServer({
    VELLUM_UI_DIR: join(app.path, "dist"),
    VELLUM_EVENTS_ENABLED: "true",
    VELLUM_PRESENCE_ENABLED: "true",
  });
  const result = { server };
  const seed = VellumClient.open(server.serverUrl);
  await seed.login("e2e", "e2epass");
  const shared = await seed.endpoint.share(PROJECT, BASE, { author: "e2e", timestamp: null, message: "init" });
  result.sharedSecond = await seed.endpoint.share(SECOND, BASE, { author: "e2e", timestamp: null, message: "init" });
  console.log(`[${app.label}] server ${server.serverUrl} serving UI + API (one origin); seeded ${PROJECT}@${shared.version}`);

  const context = await browser.newContext(); // isolated storage per app: no app sees another's OPFS or IndexedDB
  try {
    const page = await context.newPage();
    // Capture any presence-WebSocket handshake failure — a 400 means the presence endpoint isn't wired (Jetty + the
    // presence opt-in). With both enabled it must connect cleanly.
    const presenceFailures = [];
    page.on("console", (m) => {
      const t = m.text();
      if (t.toLowerCase().includes("presence") && (t.includes("400") || t.includes("failed"))) presenceFailures.push(t);
      console.log(`[${app.label} page]`, t);
    });
    page.on("pageerror", (e) => console.log(`[${app.label} pageerror]`, e.message));

    // Load the app from the SERVER's own origin — the server serves index.html + assets + engine bundles at "/".
    await page.goto(server.serverUrl + "/");

    // Log in: the server field defaults to this page's own origin (same-origin), so only credentials are needed.
    await page.getByLabel("Username").fill("e2e");
    await page.getByLabel("Password").fill("e2epass");
    await page.getByRole("button", { name: "Connect" }).click();

    await page.getByRole("button", { name: PROJECT }).first().click({ timeout: 15000 });
    try {
      await page.getByText(/base .*(trunk|v)/i).waitFor({ timeout: 60000 });
    } catch (e) {
      console.log(`[${app.label} detail panel]\n` + (await page.locator(".detail").innerText().catch(() => "(no .detail)")));
      throw e;
    }

    const input = page.getByLabel("New value");
    await input.waitFor({ timeout: 15000 });
    await input.fill("edited-via-server-ui");
    await page.getByRole("button", { name: /record edit/i }).click();
    await page.getByText(/\d+ pending/).waitFor({ timeout: 15000 });
    await page.getByRole("button", { name: /commit \(rebase\)/i }).click();
    await page.getByText(/\d+ pending/).waitFor({ state: "detached", timeout: 30000 });

    const head = await seed.endpoint.headOf(PROJECT, BRANCH);
    const checkout = await seed.endpoint.checkout(PROJECT, BRANCH);
    result.sharedVersion = shared.version;
    result.head = head;
    result.title = ((checkout.project?.elements ?? []).find((e) => e.id === "book")?.attributes?.title ?? {}).v;
    result.presenceFailures = presenceFailures;

    // Forget the project that is OPEN in the editor, with an edit still pending, from its catalog row. The app forgets
    // it through the editor's binding, the only worker allowed to hold that workspace. Before that it used a transient
    // admin worker on the literal branch "main", which on this server's default branch ("trunk") is another workspace:
    // the row went away, and on re-open the editor came back at the old base with the pending edit, as nothing was
    // deleted.
    await input.fill("pending-before-forget");
    await page.getByRole("button", { name: /record edit/i }).click();
    await page.getByText(/1 pending/).waitFor({ timeout: 15000 });
    await page.getByTitle(`Forget ${PROJECT}`).first().click({ timeout: 15000 });
    result.forgetClosed = await page.locator(".editor").waitFor({ state: "detached", timeout: 15000 }).then(() => true, () => false);
    result.forgetRowGone = await page.getByTitle(`Forget ${PROJECT}`).waitFor({ state: "detached", timeout: 15000 })
      .then(() => true, () => false);

    // ---- helpers for the rest -----------------------------------------------------------------------------------
    const open = async (name) => {
      await page.getByRole("button", { name }).first().click({ timeout: 15000 });
      await page.getByText(/base .*(trunk|v)/i).waitFor({ timeout: 60000 });
    };
    const recordPending = async (value) => {
      await page.getByLabel("New value").fill(value);
      await page.getByRole("button", { name: /record edit/i }).click();
      await page.getByText(/\d+ pending/).waitFor({ timeout: 15000 });
    };
    /** Opens `name` and reads what the editor shows; a real forget leaves nothing local to recover. */
    const reopen = async (name) => {
      await open(name);
      await page.waitForTimeout(1000); // a recovered workspace would show its pending badge with the first render
      return {
        heading: await page.locator(".editor h3").innerText().catch(() => null),
        value: await page.getByLabel("New value").inputValue().catch(() => null),
      };
    };

    // Re-open: a real forget left nothing local, so this is a fresh checkout at the server head with nothing pending.
    result.reopened = await reopen(PROJECT);

    // ---- Forget all, and Reset: each over two stored projects with an edit pending in both, one open, one closed. ----
    /** SECOND gets an edit and is then closed by opening PROJECT, which gets one too and stays open for the action. */
    const twoPending = async (tag) => {
      await open(SECOND);
      await recordPending(`second-${tag}`);
      await open(PROJECT); // closes SECOND's editor, whose worker releases the workspace
      await recordPending(`first-${tag}`);
    };
    // "Nothing stored" is judged the same way in every app: no catalog row (each titled "Forget <project>") is left.
    // The React app also prints "No projects are stored locally."; the Svelte and Vue apps print nothing then.
    const runAction = async ([button, confirm]) => {
      await page.getByRole("button", { name: button, exact: true }).click({ timeout: 15000 });
      await page.getByRole("button", { name: confirm }).click({ timeout: 15000 });
      return {
        closed: await page.locator(".editor").waitFor({ state: "detached", timeout: 30000 }).then(() => true, () => false),
        emptied: await page.locator('[title^="Forget "]').first().waitFor({ state: "detached", timeout: 30000 })
          .then(() => true, () => false),
      };
    };
    for (const key of ["forgetAll", "reset"]) {
      await twoPending(key);
      const after = await runAction(app[key]);
      result[key] = { ...after, first: await reopen(PROJECT), second: await reopen(SECOND) };
    }
  } finally {
    await context.close();
    server.kill();
  }
  return result;
}

const browser = await chromium.launch({ executablePath: resolveHeadlessShell(), args: ["--no-sandbox"] });
const results = {};
try {
  for (const app of APPS) {
    // One app's failure must not hide the others' results: record it, and let its checks fail.
    results[app.label] = await runApp(browser, app).catch((error) => ({ error: String(error?.stack ?? error) }));
  }
} finally {
  await browser.close();
}

/** An editor read that is a fresh checkout at `head`: that base, nothing pending, and the committed `value`. */
const fresh = (read, head, value) =>
  typeof read?.heading === "string" && new RegExp(`base\\s+${head}\\b`).test(read.heading)
    && !/pending/.test(read.heading) && read.value === value;

/** One app's twelve checks: the same-origin edit loop, Forget on the open project, then Forget all and Reset. */
function checksFor(label, r) {
  /**
   * Three per action. After it, the editor has closed and nothing is stored locally; then each project, reopened, is a
   * fresh checkout at its server head with nothing pending: PROJECT was open in the editor (forgotten through its
   * binding), SECOND was stored but closed (forgotten by the admin, on its own branch). Both had an edit pending.
   */
  const actionChecks = (action, a) => [
    [`${label}: ${action}: the editor closed and nothing is stored locally`, a?.closed === true && a?.emptied === true],
    [`${label}: ${action}: the project that was OPEN in the editor reopens fresh at the server head, its pending edit gone`,
      fresh(a?.first, r?.head, "edited-via-server-ui")],
    [`${label}: ${action}: the project that was stored but closed reopens fresh at its server head, its pending edit gone`,
      fresh(a?.second, r?.sharedSecond?.version, "orig")],
  ];
  return [
    [`${label}: the app loaded and logged in from the server's own origin (same-origin serving)`, r?.head !== undefined],
    [`${label}: the live server head advanced past the seeded version`, !!r?.head && r.head !== r.sharedVersion],
    [`${label}: the committed head carries the app's edited value`, r?.title === "edited-via-server-ui"],
    [`${label}: the 'also here' presence WebSocket connected (Jetty + presence enabled — no handshake failure)`,
      Array.isArray(r?.presenceFailures) && r.presenceFailures.length === 0],
    [`${label}: Forget on the project open in the editor, with an edit pending, closed the editor and removed its catalog row`,
      r?.forgetClosed === true && r?.forgetRowGone === true],
    [`${label}: the forgotten workspace is really gone: re-opening checks out fresh at the server head with nothing pending (the edit pending before Forget does not come back)`,
      fresh(r?.reopened, r?.head, "edited-via-server-ui")],
    ...actionChecks("Forget all", r?.forgetAll),
    ...actionChecks("Reset", r?.reset),
  ];
}

const checks = APPS.flatMap((app) => checksFor(app.label, results[app.label]));
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 36; // 4 → 6 (Forget on the open project) → 12 (Forget all, Reset) → 36 (the Svelte and Vue apps)
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 36. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
  exitCode = 1;
}
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) {
  for (const app of APPS) {
    const { server, ...r } = results[app.label] ?? {};
    console.log(`\n${app.label} result:\n` + JSON.stringify(r, null, 2));
    if (server) console.log(`\n${app.label} server tail:\n` + server.logTail());
  }
}
console.log(
  exitCode === 0
    ? `\nserver-serves-UI exercise: ${checks.length}/${checks.length} checks pass — for each of the React, Svelte and Vue\n` +
        "example apps, the real Vellum server served the built app (index + assets + engine bundles) at / off its own\n" +
        "origin, the app booted the offline engine same-origin and drove a real edit → commit that advanced the live head,\n" +
        "the 'also here' presence WebSocket connected (Jetty), and Forget, Forget all and Reset really deleted the\n" +
        "workspaces, open and closed — the packaged-desktop model, without file:// ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
