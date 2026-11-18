/**
 * The **cross-client conflict-resolution** exercise (ADR 0015 phase 4, spec §7.1) — two real browsers editing the *same
 * attribute* offline, contending their commits through the actual SPA UI. Where `run-spa-two-client.mjs` shows one
 * client's commit propagating to a passive second, this makes the second client an active writer that *loses the race*
 * and recovers: both clients check out the same base and edit the same string attribute to different values offline;
 * client A commits first (its base is current), so the head advances to A's value; then client B commits, and its value
 * must land on top. The converged head carries **B's value** (PreferLocal won the same-attribute conflict) at a new
 * version above A's, driven through two real browser UIs over the server-serves-UI (same-origin) model.
 *
 * <p>B can get there by two paths, and each app runs both, each asserting the one it took. **Stale:** the server
 * runs without version events, so B never hears of A's commit and commits from the seed base; its first commit is
 * refused with a real **HTTP 409**, and the commit-first `commitWithRebase` loop reconciles (PreferLocal) and retries.
 * **Pull-first:** version events are on, and the example editors run `update` on one, so B pulls A's commit and
 * reconciles under PreferLocal before it commits; its commit then lands with no 409. The run waits for B's editor to
 * show A's version before B commits, so the path is chosen, not raced. The tier was written for the first path. The
 * second appeared when the editors began pulling on a version event, and until each was asserted the tier could not
 * say which one a run had taken.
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
const escapeRegExp = (v) => v.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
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

/** B's commit requests in a context, as statuses: `POST /projects/<id>/commit` or `/commit-stream`. */
const COMMIT_URL = /\/projects\/[^/?]+\/commit(-stream)?(\?|$)/;

/**
 * One app, one path. `path` is "stale" (no version events: B commits from the seed base and must ride a 409) or
 * "pulled" (events on: the run waits until B's editor has pulled A's commit, then B commits with no 409).
 */
async function runPath(browser, app, path) {
  const server = await startServer({
    VELLUM_UI_DIR: app.dist,
    ...(path === "pulled" ? { VELLUM_EVENTS_ENABLED: "true" } : {}),
  });
  const seed = VellumClient.open(server.serverUrl);
  await seed.login("e2e", "e2epass");
  const shared = await seed.endpoint.share(PROJECT, BASE, { author: "e2e", timestamp: null, message: "init" });
  console.log(`[${app.label} ${path}] server ${server.serverUrl} (events ${path === "pulled" ? "on" : "off"}); seeded ${PROJECT}@${shared.version}`);

  /** Opens one client in its own isolated context (its own OPFS + IndexedDB), logs in, opens the project, and waits
   *  for its offline editor to be ready. Records the statuses of the context's commit requests, worker ones included. */
  const contexts = [];
  async function openClient(label) {
    const context = await browser.newContext();
    contexts.push(context);
    const commits = [];
    context.on("response", (response) => {
      if (response.request().method() === "POST" && COMMIT_URL.test(response.url())) commits.push(response.status());
    });
    const page = await context.newPage();
    page.on("pageerror", (e) => console.log(`[${app.label} ${path} ${label} pageerror]`, e.message));
    await page.goto(server.serverUrl + "/");
    await page.getByLabel("Username").fill("e2e");
    await page.getByLabel("Password").fill("e2epass");
    await page.getByRole("button", { name: "Connect" }).click();
    await page.getByRole("button", { name: PROJECT }).first().click({ timeout: 15000 });
    try {
      await page.getByText(/base .*(trunk|v)/i).waitFor({ timeout: 60000 });
    } catch (e) {
      console.log(`[${app.label} ${path} ${label} detail]\n` + (await page.locator(".detail").innerText().catch(() => "(no .detail)")));
      throw e;
    }
    return { page, commits };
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

    // Choose the path rather than race it. Pulled: wait until B's editor shows A's version, its own edit still pending.
    // Stale: give an event the time it would need to arrive, so a pull that should not happen has the chance to.
    if (path === "pulled") {
      await b.page.locator(".editor h3").getByText(new RegExp("base\\s+" + escapeRegExp(result.aHead)))
        .waitFor({ timeout: 30000 }).catch(() => undefined);
    } else {
      await b.page.waitForTimeout(3000);
    }
    result.bHeadingBeforeCommit = await b.page.locator(".editor h3").innerText().catch(() => null);

    // Client B commits second, through commitWithRebase. The pending badge clearing with no error is the UI-visible
    // proof that it landed; the commit statuses say how. Recorded rather than thrown: a commit that never lands must
    // fail its own checks and leave the statuses and heading recorded above, not discard the run. It used to throw,
    // and a falsification that broke only the retry erased every check for that app, both paths included.
    result.bCommitted = await commit(b.page).then(() => true, () => false);
    result.bErrorText = (await b.page.locator(".editor .error").innerText().catch(() => "")) || "";
    result.bCommitStatuses = [...b.commits];
    result.finalHead = await seed.endpoint.headOf(PROJECT, BRANCH);
    const finalCheckout = await seed.endpoint.checkout(PROJECT, BRANCH);
    result.finalTitle = ((finalCheckout.project?.elements ?? []).find((e) => e.id === "book")?.attributes?.title ?? {}).v;
  } finally {
    for (const context of contexts) await context.close();
    server.kill();
  }
  return result;
}

/** One app's scenario: the conflict twice, once down each path. Each path is caught on its own, so one cannot erase the other. */
async function runApp(browser, app) {
  const caught = (path) => runPath(browser, app, path).catch((error) => ({ error: String(error?.stack ?? error) }));
  return { stale: await caught("stale"), pulled: await caught("pulled") };
}

const browser = await chromium.launch({ executablePath: resolveHeadlessShell(), args: ["--no-sandbox"] });
let results;
try {
  results = await forEachApp(apps, (app) => runApp(browser, app));
} finally {
  await browser.close();
}

/** Whether an editor heading shows `base <version>` with exactly one edit pending. */
const at = (heading, version) =>
  typeof heading === "string" && new RegExp(`base\\s+${escapeRegExp(version ?? "?")}\\b`).test(heading) && /\b1 pending\b/.test(heading);
const ok = (status) => status >= 200 && status < 300;

/** One path's seven checks: the five the tier always had, and two that say which path B took. */
function pathChecks(label, path, result = {}) {
  const tag = `${label} ${path}`;
  const statuses = Array.isArray(result.bCommitStatuses) ? result.bCommitStatuses : [];
  const which = path === "stale"
    ? [
      [`${tag}: B committed from the STALE seed base (its editor still read base ${result.seedVersion}, its edit pending)`,
        at(result.bHeadingBeforeCommit, result.seedVersion)],
      [`${tag}: B's first commit was refused with a real HTTP 409, and commitWithRebase's retry landed (statuses ${statuses.join(",") || "none seen"})`,
        statuses[0] === 409 && statuses.length >= 2 && ok(statuses[statuses.length - 1])],
    ]
    : [
      [`${tag}: B PULLED A's commit before committing (its editor read base ${result.aHead}, its own edit still pending)`,
        at(result.bHeadingBeforeCommit, result.aHead)],
      [`${tag}: B's commit was seen and none was refused: no 409 on this path (statuses ${statuses.join(",") || "none seen"})`,
        statuses.length >= 1 && statuses.every(ok)],
    ];
  return [
    [`${tag}: both clients opened the project and the offline editor in isolated contexts`, result.bothOpened === true],
    [`${tag}: client A's commit landed first, advancing the head past the seed with A's value`,
      !!result.aHead && result.aHead !== result.seedVersion && result.aTitle === A_VALUE],
    [`${tag}: client B's same-attribute commit succeeded through the UI (no error, pending cleared)`,
      result.bCommitted === true && result.bErrorText === ""],
    [`${tag}: B's commit produced a NEW head above A's (committed on top, not a no-op or clobber)`,
      !!result.finalHead && result.finalHead !== result.aHead && result.finalHead !== result.seedVersion],
    [`${tag}: the converged head carries B's value — PreferLocal resolved the same-attribute conflict in B's favor`,
      result.finalTitle === B_VALUE],
    ...which,
  ];
}

const checks = apps.flatMap(({ label }) => {
  const r = results[label] ?? {};
  return [...pathChecks(label, "stale", r.stale), ...pathChecks(label, "pulled", r.pulled)];
});
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 42; // 5 → 15 for the Svelte and Vue apps; 15 → 42 for both paths per app, each asserting which it took
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 42. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
  exitCode = 1;
}
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) {
  for (const { label } of apps) {
    for (const path of ["stale", "pulled"]) {
      const { server, ...r } = results[label]?.[path] ?? results[label] ?? {};
      console.log(`\n${label} ${path} result:\n` + JSON.stringify(r, null, 2));
      if (server) console.log(`\n${label} ${path} server tail:\n` + server.logTail());
    }
  }
}
console.log(
  exitCode === 0
    ? `\ntwo-client conflict exercise: ${checks.length}/${checks.length} checks pass — in each of the React, Svelte and Vue\n` +
        "example apps, two Chromium clients edited the same attribute offline and A committed first, twice over: once with\n" +
        "B stale (no version events), riding a real 409 → commitWithRebase (PreferLocal) → retry, and once with B pulling\n" +
        "A's commit first and committing with no 409 — each run asserting the path it took, both converging on B's value ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
