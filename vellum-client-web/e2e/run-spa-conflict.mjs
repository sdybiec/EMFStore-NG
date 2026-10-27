/**
 * The **cross-client conflict-resolution** exercise (ADR 0015 phase 4, spec §7.1) — two real browsers editing the *same
 * attribute* offline, contending their commits through the actual SPA UI. Where `run-spa-two-client.mjs` shows one
 * client's commit propagating to a passive second, this makes the second client an active writer that *loses the race*
 * and recovers: both clients check out the same base and edit the same string attribute to different values offline;
 * client A commits first (its base is current), so the head advances to A's value; then client B commits — but B's engine
 * still sits at the stale base, so its first commit hits a **real HTTP 409**, and the commit-first `commitWithRebase`
 * loop reconciles (PreferLocal re-records B's same-attribute edit against A's new base) and retries, landing B's value on
 * top. The converged head carries **B's value** (PreferLocal won the same-attribute conflict) at a new version above A's —
 * the production optimistic-push path driven through two real browser UIs, over the server-serves-UI (same-origin) model.
 *
 *   node vellum-client-web/e2e/run-spa-conflict.mjs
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

const server = await startServer({
  VELLUM_UI_DIR: SPA_DIST,
  VELLUM_EVENTS_ENABLED: "true",
  VELLUM_PRESENCE_ENABLED: "true",
});
const seed = VellumClient.open(server.serverUrl);
await seed.login("e2e", "e2epass");
const shared = await seed.endpoint.share(PROJECT, BASE, { author: "e2e", timestamp: null, message: "init" });
console.log(`server ${server.serverUrl} serving UI + API (one origin)\nseeded ${PROJECT}@${shared.version}`);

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

/** Opens one SPA client in its own isolated context (its own OPFS + IndexedDB), logs in, opens the project, and waits
 *  for its offline editor to be ready — returning the page and the context for teardown. */
async function openClient(browser, label) {
  const context = await browser.newContext();
  const page = await context.newPage();
  page.on("pageerror", (e) => console.log(`[${label} pageerror]`, e.message));
  await page.goto(server.serverUrl + "/");
  await page.getByLabel("Username").fill("e2e");
  await page.getByLabel("Password").fill("e2epass");
  await page.getByRole("button", { name: "Connect" }).click();
  await page.getByRole("button", { name: PROJECT }).click({ timeout: 15000 });
  try {
    await page.getByText(/base .*(trunk|v)/i).waitFor({ timeout: 60000 });
  } catch (e) {
    console.log(`[${label} detail]\n` + (await page.locator(".detail").innerText().catch(() => "(no .detail)")));
    throw e;
  }
  return { context, page };
}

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

const browser = await chromium.launch({ executablePath: headShell(), args: ["--no-sandbox"] });
const result = {};
try {
  const a = await openClient(browser, "A");
  const b = await openClient(browser, "B");
  result.bothOpened = true;

  // Both clients edit the SAME attribute (book.title) to different values, offline, against the same seed base — a true
  // concurrent same-attribute conflict. Record both before either commits so neither engine has pulled the other's base.
  await recordEdit(b.page, B_VALUE);
  await recordEdit(a.page, A_VALUE);

  // Client A commits first: its base is still the current head, so this lands cleanly and advances the head to A's value.
  await commit(a.page);
  result.seedVersion = shared.version;
  result.aHead = await seed.endpoint.headOf(PROJECT, BRANCH);
  const aCheckout = await seed.endpoint.checkout(PROJECT, BRANCH);
  result.aTitle = ((aCheckout.project?.elements ?? []).find((e) => e.id === "book")?.attributes?.title ?? {}).v;

  // Client B commits second. B's engine still sits at the stale seed base (a refresh from A's version event re-reads but
  // never pulls), so B's first commit hits a real HTTP 409; commitWithRebase reconciles (PreferLocal re-records B's
  // same-attribute edit against A's new base) and retries — landing B's value on top. The pending badge clearing (no
  // error) is the UI-visible proof the rebase succeeded.
  const bError = [];
  b.page.on("console", (m) => {
    if (/error/i.test(m.text())) bError.push(m.text());
  });
  await commit(b.page);
  result.bCommitted = true;
  result.bErrorText = (await b.page.locator(".editor .error").innerText().catch(() => "")) || "";
  result.finalHead = await seed.endpoint.headOf(PROJECT, BRANCH);
  const finalCheckout = await seed.endpoint.checkout(PROJECT, BRANCH);
  result.finalTitle = ((finalCheckout.project?.elements ?? []).find((e) => e.id === "book")?.attributes?.title ?? {}).v;
} finally {
  await browser.close();
  server.kill();
}

const checks = [
  ["both clients opened the project and the offline editor in isolated contexts", result.bothOpened === true],
  ["client A's commit landed first, advancing the head past the seed with A's value",
    result.aHead && result.aHead !== result.seedVersion && result.aTitle === A_VALUE],
  ["client B's same-attribute commit succeeded through the UI despite the stale base (no error, pending cleared)",
    result.bCommitted === true && result.bErrorText === ""],
  ["B's commit produced a NEW head above A's (the rebase committed on top, not a no-op or clobber)",
    result.finalHead && result.finalHead !== result.aHead && result.finalHead !== result.seedVersion],
  ["the converged head carries B's value — PreferLocal resolved the same-attribute conflict in B's favor",
    result.finalTitle === B_VALUE],
];
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 5;
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 5. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
  exitCode = 1;
}
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) console.log("\nresult:\n" + JSON.stringify(result, null, 2), "\nserver tail:\n" + server.logTail());
console.log(
  exitCode === 0
    ? `\ntwo-client conflict exercise: ${checks.length}/${checks.length} checks pass — two independent Chromium clients\n` +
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
