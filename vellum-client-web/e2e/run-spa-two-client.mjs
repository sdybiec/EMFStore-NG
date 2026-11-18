/**
 * The **two-client live auto-update** exercise (ADR 0015 phase 3/4) — the one proof no single-client runner can give:
 * that a commit by one browser propagates *live* to a second, independent browser through the version-event SSE stream,
 * with no reload. The real Vellum server serves the built SPA at {@code /} off its own origin ({@code VELLUM_UI_DIR} →
 * {@link StaticSite}) with the realtime opt-ins on ({@code VELLUM_EVENTS_ENABLED} + {@code VELLUM_PRESENCE_ENABLED}) —
 * the desktop's own config. In real Chromium it opens **two isolated browser contexts** (client A and client B — each
 * its own OPFS + IndexedDB, so both offline engines open without contending the single-writer lock), logs both in, and
 * opens the same project in each. Once client B's realtime stream is live ({@code ● open}), client A edits a string
 * attribute and commits through the offline editor. Client B — untouched — must **auto-advance**: its version-event
 * stream delivers A's commit, so its detail view re-fetches and its History shows {@code latest <A's head>} and its Head
 * field updates to that version, all without B navigating or reloading. This is the browser-tier counterpart of the RCP
 * AutoUpdater, proven across two real clients.
 *
 * <p>Run against each of the three example apps, React, Svelte and Vue (`spa-apps.mjs`), each with its own fresh server
 * and its own browser contexts. Until then every SPA tier drove the React app alone.
 *
 *   node vellum-client-web/e2e/run-spa-two-client.mjs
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
const PROJECT = "spa-two-client";
const BRANCH = "trunk"; // the server's default branch (Branch.DEFAULT), where a shared project lands
const escapeRegExp = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
/**
 * `version` as a whole word, optionally after `prefix` ("latest", "base"): `v1` must not match `v10` or `v11`. Every
 * version match here was a bare substring until the conflict tier found Vue's editor heading reading "base v01
 * pending", a version run into the next word, which a `base\s+v0` match accepts. This tier's matches would have
 * accepted it the same way.
 */
const versionWord = (version, prefix = "") =>
  new RegExp((prefix ? `\\b${prefix}\\s+` : "\\b") + escapeRegExp(version) + "\\b");

/** One app's scenario: a fresh server serving that app; client A commits, client B must follow without a reload. */
async function runApp(browser, app) {
  // The server serves the app at "/" and enables the realtime features the desktop turns on: the version-event SSE
  // stream (auto-update — the star of this exercise) + the "also here" presence WebSocket. Mirrors
  // `desktopConfigFromResources`.
  const server = await startServer({
    VELLUM_UI_DIR: app.dist,
    VELLUM_EVENTS_ENABLED: "true",
    VELLUM_PRESENCE_ENABLED: "true",
  });
  const seed = VellumClient.open(server.serverUrl);
  await seed.login("e2e", "e2epass");
  const shared = await seed.endpoint.share(PROJECT, BASE, { author: "e2e", timestamp: null, message: "init" });
  console.log(`[${app.label}] server ${server.serverUrl} serving UI + API (one origin); seeded ${PROJECT}@${shared.version}`);

  /** Opens one client in its own isolated context: loads the app from the server origin, logs in, opens the project,
   *  and waits for the offline editor to be ready. */
  const contexts = [];
  async function openClient(label) {
    const context = await browser.newContext();
    contexts.push(context);
    const page = await context.newPage();
    page.on("pageerror", (e) => console.log(`[${app.label} ${label} pageerror]`, e.message));
    await page.goto(server.serverUrl + "/");
    await page.getByLabel("Username").fill("e2e");
    await page.getByLabel("Password").fill("e2epass");
    await page.getByRole("button", { name: "Connect" }).click();
    await page.getByRole("button", { name: PROJECT }).first().click({ timeout: 15000 });
    try {
      await page.getByText(/base .*(trunk|v)/i).waitFor({ timeout: 60000 });
    } catch (e) {
      console.log(`[${app.label} ${label} detail]\n` + (await page.locator(".detail").innerText().catch(() => "(no .detail)")));
      throw e;
    }
    return { page };
  }

  const result = { server };
  try {
    // Open both clients — two isolated contexts, so both offline engines open (each its own OPFS writer lock).
    const a = await openClient("A");
    const b = await openClient("B");
    result.bothOpened = true;

    // Wait until client B's version-event stream is live, so it will actually receive A's commit (not miss it in a race).
    await b.page.getByText(/●\s*open/i).waitFor({ timeout: 20000 });

    // Client A edits a string attribute and commits through the offline editor.
    const input = a.page.getByLabel("New value");
    await input.waitFor({ timeout: 15000 });
    await input.fill("edited-by-A");
    await a.page.getByRole("button", { name: /record edit/i }).click();
    await a.page.getByText(/\d+ pending/).waitFor({ timeout: 15000 });
    await a.page.getByRole("button", { name: /commit \(rebase\)/i }).click();
    await a.page.getByText(/\d+ pending/).waitFor({ state: "detached", timeout: 30000 });

    // Server truth: the head advanced past the seed, carrying A's value.
    const head = await seed.endpoint.headOf(PROJECT, BRANCH);
    const checkout = await seed.endpoint.checkout(PROJECT, BRANCH);
    result.sharedVersion = shared.version;
    result.head = head;
    result.title = ((checkout.project?.elements ?? []).find((e) => e.id === "book")?.attributes?.title ?? {}).v;

    // Client B — untouched — must auto-update: its SSE stream delivers A's commit, so its History shows "latest <head>"
    // and its Head field re-fetches to that version. No reload, no interaction on B.
    await b.page.getByText(versionWord(head, "latest")).waitFor({ timeout: 20000 });
    result.bHistoryLatest = true;
    await b.page.locator(".rubric").getByText(versionWord(head)).first().waitFor({ timeout: 20000 });
    result.bHeadAfter = await b.page.locator(".rubric").innerText().catch(() => "");

    // B's OFFLINE EDITOR must follow too, and it is a different claim from the two above. History and Head are online
    // reads the detail panel re-fetches on every event; the editor is the offline engine, which moves only when the
    // app runs `update`. This runner checked only the online panels, and passed while all three example apps' editors
    // called `refresh` on the event and stayed at the old base: a probe added here read B's editor at `base v0`, value
    // `orig`, five seconds after its History showed v1. Recorded rather than thrown, so every check still prints.
    result.bEditorBase = await b.page.locator(".editor h3").getByText(versionWord(head, "base"))
      .waitFor({ timeout: 20000 }).then(() => true, () => false);
    result.bEditorValue = await b.page.getByLabel("New value").inputValue().catch(() => null);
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
    [`${label}: both clients opened the project and the offline editor in isolated contexts`, result.bothOpened === true],
    [`${label}: the live server head advanced past the seeded version (client A's UI commit)`, !!result.head && result.head !== result.sharedVersion],
    [`${label}: the committed head carries client A's edited value`, result.title === "edited-by-A"],
    [`${label}: client B auto-updated live: its History shows A's committed version (SSE, no reload)`, result.bHistoryLatest === true],
    [`${label}: client B's Head field re-fetched to A's committed version`, typeof result.bHeadAfter === "string" && !!result.head && versionWord(result.head).test(result.bHeadAfter)],
    [`${label}: client B's OFFLINE EDITOR pulled A's commit: its engine's base is A's version, not only the online panels`, result.bEditorBase === true],
    [`${label}: client B's offline editor shows A's edited value`, result.bEditorValue === "edited-by-A"],
  ];
});
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 21; // 5 → 7 for the two offline-editor checks; 7 → 21 when the Svelte and Vue apps joined
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 21. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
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
    ? `\ntwo-client live auto-update exercise: ${checks.length}/${checks.length} checks pass — in each of the React, Svelte\n` +
        "and Vue example apps, two independent Chromium clients opened the same project (each its own offline engine over its own OPFS), client A committed through the\n" +
        "offline editor, and client B auto-advanced to A's version live over the version-event SSE stream — its online\n" +
        "panels and its offline editor both — no reload ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
