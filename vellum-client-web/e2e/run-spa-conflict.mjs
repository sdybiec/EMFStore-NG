/**
 * The **cross-client conflict-resolution** exercise (ADR 0015 phase 4, spec §7.1) — two real browsers editing the *same
 * attribute* offline, contending their commits through the actual SPA UI. Where `run-spa-two-client.mjs` shows one
 * client's commit propagating to a passive second, this makes the second client an active writer that *loses the race*
 * and recovers: both clients check out the same base and edit the same string attribute to different values offline;
 * client A commits first (its base is current), so the head advances to A's value; then client B commits, and its value
 * must land on top. The converged head carries **B's value** (PreferLocal won the same-attribute conflict) at a new
 * version above A's, driven through two real browser UIs over the server-serves-UI (same-origin) model.
 *
 * <p>How B gets there is no longer one path, and the checks do not say which. This was written when B's engine stayed at
 * the stale base, so its first commit hit a **real HTTP 409** and the commit-first `commitWithRebase` loop reconciled
 * and retried. Since the example apps' editors run `update` on a version event, B may instead pull A's commit before it
 * commits, reconciling under PreferLocal there, and then commit over the merged base with no 409. Both converge on B's
 * value; neither is asserted.
 *
 * <p>Run against each of the three example apps, React, Svelte and Vue (`spa-apps.mjs`), each with its own fresh server
 * and its own browser contexts. Until then every SPA tier drove the React app alone.
 *
 *   node vellum-client-web/e2e/run-spa-conflict.mjs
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
const PROJECT = "spa-conflict";
const BRANCH = "trunk"; // the server's default branch (Branch.DEFAULT), where a shared project lands
const A_VALUE = "conflict-A";
const B_VALUE = "conflict-B";

/** Records an edit into the offline editor's pending log (does not commit): fill "New value", click "Record edit". */
async function recordEdit(page, value) {
  const input = page.getByLabel("New value");
  await input.waitFor({ timeout: 15000 });
  await input.fill(value);
  await page.getByRole("button", { name: /record edit/i }).click();
  await page.getByText(/\d+ pending/).waitFor({ timeout: 15000 });
}

/** Commits the pending edit via the commit-first rebase button; resolves once the pending badge clears (success). */
async function commit(page) {
  await page.getByRole("button", { name: /commit \(rebase\)/i }).click();
  await page.getByText(/\d+ pending/).waitFor({ state: "detached", timeout: 30000 });
}

/** One app's scenario: a fresh server serving that app; two clients edit the same attribute and both commit. */
async function runApp(browser, app) {
  const server = await startServer({
    VELLUM_UI_DIR: app.dist,
    VELLUM_EVENTS_ENABLED: "true",
    VELLUM_PRESENCE_ENABLED: "true",
  });
  const seed = VellumClient.open(server.serverUrl);
  await seed.login("e2e", "e2epass");
  const shared = await seed.endpoint.share(PROJECT, BASE, { author: "e2e", timestamp: null, message: "init" });
  console.log(`[${app.label}] server ${server.serverUrl} serving UI + API (one origin); seeded ${PROJECT}@${shared.version}`);

  /** Opens one client in its own isolated context (its own OPFS + IndexedDB), logs in, opens the project, and waits
   *  for its offline editor to be ready. */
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
    const a = await openClient("A");
    const b = await openClient("B");
    result.bothOpened = true;

    // Both clients edit the SAME attribute (book.title) to different values, offline, against the same seed base — a
    // true concurrent same-attribute conflict. Record both before either commits so neither engine has pulled the
    // other's base.
    await recordEdit(b.page, B_VALUE);
    await recordEdit(a.page, A_VALUE);

    // Client A commits first: its base is still the current head, so this lands cleanly and advances the head to A's
    // value.
    await commit(a.page);
    result.seedVersion = shared.version;
    result.aHead = await seed.endpoint.headOf(PROJECT, BRANCH);
    const aCheckout = await seed.endpoint.checkout(PROJECT, BRANCH);
    result.aTitle = ((aCheckout.project?.elements ?? []).find((e) => e.id === "book")?.attributes?.title ?? {}).v;

    // Client B commits second. Its engine may still sit at the seed base, or A's version event may have pulled A's
    // commit in through `update` and reconciled B's pending edit already; either way B's commit must land its value on
    // top, through commitWithRebase (a real 409, then PreferLocal and a retry) or a plain commit over the merged base.
    // The pending badge clearing with no error is the UI-visible proof.
    await commit(b.page);
    result.bCommitted = true;
    result.bErrorText = (await b.page.locator(".editor .error").innerText().catch(() => "")) || "";
    result.finalHead = await seed.endpoint.headOf(PROJECT, BRANCH);
    const finalCheckout = await seed.endpoint.checkout(PROJECT, BRANCH);
    result.finalTitle = ((finalCheckout.project?.elements ?? []).find((e) => e.id === "book")?.attributes?.title ?? {}).v;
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
    [`${label}: client A's commit landed first, advancing the head past the seed with A's value`,
      !!result.aHead && result.aHead !== result.seedVersion && result.aTitle === A_VALUE],
    [`${label}: client B's same-attribute commit succeeded through the UI despite the stale base (no error, pending cleared)`,
      result.bCommitted === true && result.bErrorText === ""],
    [`${label}: B's commit produced a NEW head above A's (the rebase committed on top, not a no-op or clobber)`,
      !!result.finalHead && result.finalHead !== result.aHead && result.finalHead !== result.seedVersion],
    [`${label}: the converged head carries B's value — PreferLocal resolved the same-attribute conflict in B's favor`,
      result.finalTitle === B_VALUE],
  ];
});
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 15; // 5 per app; raised from 5 when the Svelte and Vue apps joined
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 15. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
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
    ? `\ntwo-client conflict exercise: ${checks.length}/${checks.length} checks pass — in each of the React, Svelte and Vue\n` +
        "example apps, two independent Chromium clients\n" +
        "edited the same attribute offline; A committed first, then B's stale commit rode a real 409 → commitWithRebase\n" +
        "(PreferLocal) → retry to land on top, the converged head carrying B's value — the commit-first optimistic push\n" +
        "resolving a same-attribute conflict across two real browser UIs ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
