/**
 * Tier WC — the multi-browser torture tier (ADR 0015 phase 2; design note `spa-offline-torture-test-harness.md`, build
 * order step 4: "multi-browser vs one live server, the true multi-user soak"). Where Tier WB runs N users as isolated
 * *contexts* inside one Chromium (shared browser process + event loop, partitioned storage), Tier WC runs each user in a
 * **separate Chromium process** — its own OPFS/IndexedDB, its own event loop, sharing nothing with the others but the
 * live Vellum server. This is the closest the harness gets to real independent clients: genuine OS-level concurrency and
 * process isolation, so a crash or a storage quirk in one browser cannot touch another's.
 *
 * The oracle is Tier WB check A's, scaled across processes: N users check out a shared base, diverge offline on distinct
 * attributes, contend their commits against the live server (first-wins, rest rebase), then drain. The converged head
 * must carry every user's edit and all N replicas — in N different browser processes — must be value-equal.
 *
 *   node vellum-client-web/e2e/run-wc.mjs            # 2 browsers (fast)
 *   node vellum-client-web/e2e/run-wc.mjs --soak     # WC_USERS browsers (default 3), gated heavier soak
 *
 * Prerequisites are the live harness's (skips, not fails, if absent): a JDK, the server dist, the transpiled bundle, and
 * Playwright's Chromium.
 */
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { runHarness } from "./harness.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));

const SOAK = process.argv.includes("--soak");
const USERS = SOAK ? Number(process.env.WC_USERS ?? 3) : 2;

const BASE = {
  elements: [
    { id: "doc", type: "Doc", attributes: Object.fromEntries(Array.from({ length: 8 }, (_, i) => [`a${i}`, { k: "i", v: 0 }])), references: {}, maps: {}, featureMaps: {}, multiAttributes: {} },
  ],
};
const attrN = (feature, v, oldV) => ({ op: "attribute", element: "doc", feature, oldValue: { k: "i", v: oldV }, newValue: { k: "i", v } });

const result = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: join(HERE, "wb.browser.ts") }], // reuse the WB per-actor primitives
  async drive({ browser, launchBrowser, origin, bundleNames }) {
    const workerCfg = (projectId, sessionId) => ({ bundleScripts: bundleNames, projectId, baseUrl: origin, sessionId, branch: "trunk" });
    const on = (page) => (method, ...args) => page.evaluate(({ m, a }) => window.wb[m](...a), { m: method, a: args });
    const openPage = async (context) => {
      const page = await context.newPage();
      page.on("pageerror", (e) => console.log("[pageerror]", e.message));
      await page.goto(origin + "/");
      return page;
    };

    const PC = "wc-proj";
    // One user per SEPARATE browser process: browser[0] is the harness's default; the rest are fresh Chromium processes.
    const browsers = [browser];
    for (let i = 1; i < USERS; i++) browsers.push(await launchBrowser());

    const wb = [];
    const sids = [];
    for (let i = 0; i < USERS; i++) {
      const ctx = await browsers[i].newContext();
      const w = on(await openPage(ctx));
      wb.push(w);
      sids.push(await w("login", origin, "e2e", "e2epass"));
    }
    // User 0 creates the project; everyone checks out the same shared base.
    const baseVersion = await wb[0]("share", PC, "trunk", BASE);
    for (let i = 0; i < USERS; i++) {
      await wb[i]("open", `u${i}`, { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PC, sids[i]) });
      await wb[i]("checkout", `u${i}`);
    }
    const bases = [];
    for (let i = 0; i < USERS; i++) bases.push(await wb[i]("baseVersion", `u${i}`));

    // Diverge offline: each user edits its own attribute (no hard conflict), then contend against the live server.
    for (let i = 0; i < USERS; i++) await wb[i]("edit", `u${i}`, [attrN(`a${i}`, i + 1, 0)]);
    for (let i = 0; i < USERS; i++) await wb[i]("commitWithRebase", `u${i}`, `user ${i}`);
    for (let i = 0; i < USERS; i++) await wb[i]("drain", `u${i}`);

    const projects = [];
    const heads = [];
    for (let i = 0; i < USERS; i++) {
      projects.push(await wb[i]("project", `u${i}`));
      heads.push(await wb[i]("baseVersion", `u${i}`));
    }
    const serverHead = await (await fetch(origin + `/projects/${PC}/head?branch=trunk`, { headers: { "X-Session-Id": sids[0] } })).json();
    return { users: USERS, baseVersion, bases, projects, heads, serverHead };
  },
});

// ---- assertions ----------------------------------------------------------------------------------------------------
const { users, baseVersion, bases, projects, heads, serverHead } = result;
const attrs = (p) => p?.elements?.[0]?.attributes ?? {};
const feats = Array.from({ length: users }, (_, i) => `a${i}`);
const norm = (p) => JSON.stringify(feats.map((f) => attrs(p)[f]?.v));

const checks = [
  [`all ${users} users (separate browser processes) checked out the shared base`, bases.every((b) => b === baseVersion)],
  [`all ${users} users drained to the same server head`, heads.every((h) => h === serverHead?.version)],
  ["converged head carries every user's edit", feats.every((f, i) => attrs(projects[0])[f]?.v === i + 1)],
  [`all ${users} cross-process replicas are value-equal`, projects.every((p) => norm(p) === norm(projects[0]))],
];

console.log("\n=== assertions ===");
let exitCode = 0;
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) console.log("\nresult:\n" + JSON.stringify(result, null, 2).slice(0, 2000));
console.log(
  exitCode === 0
    ? `\nTier-WC multi-browser torture: ${checks.length}/${checks.length} checks pass — ${users} users in ${users} separate\n` +
        "Chromium processes (each its own OPFS + IndexedDB + event loop) diverged offline and contended commits against\n" +
        "one live Vellum server, then converged to a single head carrying every user's edit, value-equal across processes ✓"
    : "\nFAILED",
);
process.exit(exitCode);
