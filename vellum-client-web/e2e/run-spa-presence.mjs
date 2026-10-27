/**
 * The **two-user presence** exercise (ADR 0015 phase 3/4) — the "also here" feature proven browser-to-browser. Two
 * *different* users open the same project in the SPA and each must see the **other** (and not themselves) in the "Also
 * here" panel, over the real presence WebSocket. This exercises the whole path the other runners don't: the SPA now
 * **announces** an editing position (so the connection becomes a visible peer — the server only lists announced
 * connections), and **self-excludes** the local user from the peer list (the server snapshot is self-inclusive).
 *
 * The real Vellum server serves the built SPA same-origin (`VELLUM_UI_DIR`) with presence + events on, and accepts two
 * users (`VELLUM_USERS`). The owner (`e2e`) shares a project and grants the second user (`ada`) READ (presence is
 * READ-gated). In real Chromium, two isolated contexts log in as the two users, open the project, and — once both have
 * announced — each sees exactly the other in "Also here".
 *
 *   node vellum-client-web/e2e/run-spa-presence.mjs
 *
 * Same prerequisites as `run-spa-server-ui.mjs` (a JDK; the server dist; the transpiled engine bundle; Playwright's
 * Chromium; the SPA's installed node_modules). Self-skips (exit 0) if any are absent.
 */
import { spawnSync } from "node:child_process";
import { existsSync, readdirSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";
import { requirePrereqs, startServer } from "./harness.mjs";
import { VellumClient } from "../dist/index.js";
import { assertDeclaredCount } from "../declared-count.mjs";

// Exit 2 for a genuine "prerequisite absent" skip, matching `harness.mjs`'s convention. A human running
// this by hand reads the SKIP: line and does not look at the code; CI reads only the code, and a skip there
// means the workflow's build steps did not produce what they claim to — which must not read as a pass.
const SKIP = 2;
const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, "../..");
const SPA = join(REPO, "vellum-example-spa");
const SPA_DIST = join(SPA, "dist");

function skip(msg) {
  console.log(`SKIP: ${msg}`);
  process.exit(SKIP);
}

// Shared with every other live tier: presence of a JDK, the server dist and the transpiled engine — and,
// the part these runners never had, a FRESHNESS check that fails when an artifact is older than the
// sources it was built from. Rolling their own existence checks meant a stale dist was used in silence.
requirePrereqs({ reads: [SPA] });
if (!existsSync(join(SPA, "node_modules"))) skip("SPA deps not installed — run `npm --prefix vellum-example-spa install`");

console.log("building the example SPA (vite build)…");
const build = spawnSync("npm", ["run", "build"], { cwd: SPA, encoding: "utf8" });
if (build.status !== 0) {
  console.log(build.stdout ?? "", build.stderr ?? "");
  // Not a skip: a build that FAILS is a defect, not an absent prerequisite, and exiting 0 on it reported
  // success for a tier that never ran.
  console.log("FAILED: the example SPA did not build");
  process.exit(1);
}
if (!existsSync(join(SPA_DIST, "engine")) || readdirSync(join(SPA_DIST, "engine")).length === 0) {
  skip("SPA build produced no dist/engine/ bundles");
}

const BASE = {
  elements: [{ id: "book", type: "Book", attributes: { title: { k: "s", v: "orig" } }, references: {}, maps: {}, featureMaps: {}, multiAttributes: {} }],
};
const PROJECT = "spa-presence";

// Two distinct users on one origin; the server serves the SPA + presence + events.
const server = await startServer({
  VELLUM_UI_DIR: SPA_DIST,
  VELLUM_EVENTS_ENABLED: "true",
  VELLUM_PRESENCE_ENABLED: "true",
  VELLUM_USERS: "e2e:e2epass,ada:adapass",
});
const seed = VellumClient.open(server.serverUrl);
await seed.login("e2e", "e2epass");
await seed.endpoint.share(PROJECT, BASE, { author: "e2e", timestamp: null, message: "init" });
await seed.acl.grant(PROJECT, "ada", "READER"); // presence is READ-gated; ada needs READ to see + be seen
console.log(`server ${server.serverUrl} serving UI + API (presence on); seeded ${PROJECT}, granted ada READER`);

const headShell = () => {
  const root = process.env.PLAYWRIGHT_BROWSERS_PATH;
  if (root && existsSync(root)) {
    const shell = readdirSync(root).find((d) => d.startsWith("chromium_headless_shell"));
    if (shell) {
      const bin = join(root, shell, "chrome-linux", "headless_shell");
      if (existsSync(bin)) return bin;
    }
  }
  return chromium.executablePath();
};

/** Log one user into the SPA (its own isolated context) and open the project — its detail view announces a position. */
async function openAs(browser, user, pass) {
  const context = await browser.newContext();
  const page = await context.newPage();
  page.on("pageerror", (e) => console.log(`[${user} pageerror]`, e.message));
  await page.goto(server.serverUrl + "/");
  await page.getByLabel("Username").fill(user);
  await page.getByLabel("Password").fill(pass);
  await page.getByRole("button", { name: "Connect" }).click();
  await page.getByRole("button", { name: PROJECT }).click({ timeout: 15000 });
  // The realtime badge going "open" confirms the version-event/presence streams are live.
  await page.getByText(/●\s*open/i).waitFor({ timeout: 30000 });
  return { context, page };
}

const browser = await chromium.launch({ executablePath: headShell(), args: ["--no-sandbox"] });
const result = {};
try {
  const a = await openAs(browser, "e2e", "e2epass"); // the owner
  const b = await openAs(browser, "ada", "adapass"); // the READER

  // Each must see the OTHER in "Also here" (count 1) once both have announced.
  await a.page.getByText(/Also here \(1\)/).waitFor({ timeout: 30000 });
  await b.page.getByText(/Also here \(1\)/).waitFor({ timeout: 30000 });
  result.aAlsoHere = await a.page.locator(".alsohere").innerText().catch(() => "");
  result.bAlsoHere = await b.page.locator(".alsohere").innerText().catch(() => "");
} finally {
  await browser.close();
  server.kill();
}

const checks = [
  ["user e2e sees ada in 'Also here' (over the presence WebSocket)", /\bada\b/.test(result.aAlsoHere ?? "")],
  ["user e2e does NOT see itself (self-excluded from the self-inclusive server snapshot)", !/\be2e\b/.test(result.aAlsoHere ?? "")],
  ["user ada sees e2e in 'Also here'", /\be2e\b/.test(result.bAlsoHere ?? "")],
  ["user ada does NOT see itself", !/\bada\b/.test(result.bAlsoHere ?? "")],
];
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 4;
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 4. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
  exitCode = 1;
}
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) console.log("\nresult:\n" + JSON.stringify(result, null, 2), "\nserver tail:\n" + server.logTail());
console.log(
  exitCode === 0
    ? `\ntwo-user presence exercise: ${checks.length}/${checks.length} checks pass — two different users opened the same\n` +
        "project in the SPA; each announced a position and saw exactly the other in 'Also here' over the real presence\n" +
        "WebSocket, with itself excluded — the browser-to-browser 'also here' feature, now functional end to end ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
