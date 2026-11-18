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
 * <p>Run against each of the three example apps, React, Svelte and Vue (`spa-apps.mjs`), each with its own fresh server
 * and its own browser contexts. Until then every SPA tier drove the React app alone.
 *
 *   node vellum-client-web/e2e/run-spa-presence.mjs
 *
 * Same prerequisites as `run-spa-server-ui.mjs` (a JDK; the server dist; the transpiled engine bundle; Playwright's
 * Chromium; the SPA's installed node_modules). Self-skips (exit 0) if any are absent.
 */
import { chromium } from "playwright";
import { resolveHeadlessShell, startServer } from "./harness.mjs";
import { forEachApp, prepareApps } from "./spa-apps.mjs";
import { VellumClient } from "../dist/index.js";
import { assertDeclaredCount } from "../declared-count.mjs";

const apps = prepareApps();

const BASE = {
  elements: [{ id: "book", type: "Book", attributes: { title: { k: "s", v: "orig" } }, references: {}, maps: {}, featureMaps: {}, multiAttributes: {} }],
};
const PROJECT = "spa-presence";

/** One app's scenario: a fresh server serving that app; two different users open the project and see each other. */
async function runApp(browser, app) {
  // Two distinct users on one origin; the server serves the app + presence + events.
  const server = await startServer({
    VELLUM_UI_DIR: app.dist,
    VELLUM_EVENTS_ENABLED: "true",
    VELLUM_PRESENCE_ENABLED: "true",
    VELLUM_USERS: "e2e:e2epass,ada:adapass",
  });
  const seed = VellumClient.open(server.serverUrl);
  await seed.login("e2e", "e2epass");
  await seed.endpoint.share(PROJECT, BASE, { author: "e2e", timestamp: null, message: "init" });
  await seed.acl.grant(PROJECT, "ada", "READER"); // presence is READ-gated; ada needs READ to see + be seen
  console.log(`[${app.label}] server ${server.serverUrl} serving UI + API (presence on); seeded ${PROJECT}, granted ada READER`);

  /** Log one user into the app (its own isolated context) and open the project — its detail view announces a position. */
  const contexts = [];
  async function openAs(user, pass) {
    const context = await browser.newContext();
    contexts.push(context);
    const page = await context.newPage();
    page.on("pageerror", (e) => console.log(`[${app.label} ${user} pageerror]`, e.message));
    await page.goto(server.serverUrl + "/");
    await page.getByLabel("Username").fill(user);
    await page.getByLabel("Password").fill(pass);
    await page.getByRole("button", { name: "Connect" }).click();
    await page.getByRole("button", { name: PROJECT }).first().click({ timeout: 15000 });
    // The realtime badge going "open" confirms the version-event/presence streams are live.
    await page.getByText(/●\s*open/i).waitFor({ timeout: 30000 });
    return { page };
  }

  const result = { server };
  try {
    const a = await openAs("e2e", "e2epass"); // the owner
    const b = await openAs("ada", "adapass"); // the READER

    // Each must see the OTHER in "Also here" (count 1) once both have announced.
    await a.page.getByText(/Also here \(1\)/).waitFor({ timeout: 30000 });
    await b.page.getByText(/Also here \(1\)/).waitFor({ timeout: 30000 });
    result.aAlsoHere = await a.page.locator(".alsohere").innerText().catch(() => "");
    result.bAlsoHere = await b.page.locator(".alsohere").innerText().catch(() => "");
  } finally {
    for (const context of contexts) await context.close();
    server.kill();
  }
  return result;
}

const browser = await chromium.launch({ executablePath: resolveHeadlessShell(), args: ["--no-sandbox"] });
let results;
try {
  results = await forEachApp(apps, (app) => runApp(browser, app));
} finally {
  await browser.close();
}

const checks = apps.flatMap(({ label }) => {
  const result = results[label] ?? {};
  return [
    [`${label}: user e2e sees ada in 'Also here' (over the presence WebSocket)`, /\bada\b/.test(result.aAlsoHere ?? "")],
    [`${label}: user e2e does NOT see itself (self-excluded from the self-inclusive server snapshot)`,
      typeof result.aAlsoHere === "string" && !/\be2e\b/.test(result.aAlsoHere)],
    [`${label}: user ada sees e2e in 'Also here'`, /\be2e\b/.test(result.bAlsoHere ?? "")],
    [`${label}: user ada does NOT see itself`, typeof result.bAlsoHere === "string" && !/\bada\b/.test(result.bAlsoHere)],
  ];
});
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 12; // 4 per app; raised from 4 when the Svelte and Vue apps joined
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 12. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
  exitCode = 1;
}
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) {
  for (const { label } of apps) {
    const { server, ...r } = results[label] ?? {};
    console.log(`\n${label} result:\n` + JSON.stringify(r, null, 2));
    if (server) console.log(`\n${label} server tail:\n` + server.logTail());
  }
}
console.log(
  exitCode === 0
    ? `\ntwo-user presence exercise: ${checks.length}/${checks.length} checks pass — in each of the React, Svelte and Vue\n` +
        "example apps, two different users opened the same\n" +
        "project in the SPA; each announced a position and saw exactly the other in 'Also here' over the real presence\n" +
        "WebSocket, with itself excluded — the browser-to-browser 'also here' feature, now functional end to end ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
