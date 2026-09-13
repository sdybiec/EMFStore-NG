/**
 * The **framework-adapter real-browser + live-server** exercise (ADR 0015 phase 4). React's offline-editing binding is
 * already proven in a real browser via the example SPA; this closes the same gap for the **Svelte** (`workspaceStore`)
 * and **Vue** (`useWorkspace`) bindings. Over the shared {@link ./harness.mjs} scaffolding (build assets → launch the
 * real Vellum server → serve a single origin → Chromium), it drives `adapters-live.browser.ts`: for each binding it
 * logs in + shares, opens the transpiled `WorkspaceHost` in a real Web Worker (real OPFS + IndexedDB + `fetch`), checks
 * out, then edits and commits **through the binding's own reactive surface** — Svelte via `subscribe`, Vue via the
 * returned refs — asserting the binding tracked the checkout/edit/commit and the live server head advanced with the
 * edited value. The reactive primitives (`svelte/store`, `vue`) run headlessly; no component/template compilation.
 *
 *   node vellum-client-web/e2e/run-adapters-live.mjs
 *
 * Same prerequisites as `run-live-loop.mjs` (a JDK; the server dist; the transpiled engine bundle; Playwright's
 * Chromium), plus the two adapter packages' installed node_modules (`svelte` / `vue`) — self-skips (exit 2) if absent.
 */
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { existsSync } from "node:fs";
import { runHarness, SKIP } from "./harness.mjs";
import { assertDeclaredCount } from "../declared-count.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, "../..");

for (const [pkg, dep] of [
  ["vellum-svelte-web", "svelte"],
  ["vellum-vue-web", "vue"],
]) {
  if (!existsSync(join(REPO, pkg, "node_modules", dep))) {
    console.log(`SKIP: ${pkg} deps not installed — run \`npm --prefix ${pkg} install\` (needs ${dep})`);
    process.exit(SKIP);
  }
}

const result = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: join(HERE, "adapters-live.browser.ts") }],
  async drive({ browser, origin, bundleNames }) {
    const page = await browser.newPage();
    page.on("console", (m) => console.log("[page]", m.text()));
    page.on("pageerror", (e) => console.log("[pageerror]", e.message));
    await page.goto(origin + "/");
    const base = { serverUrl: origin, username: "e2e", password: "e2epass", branch: "trunk", workerUrl: "/worker.bundle.js", bundleScripts: bundleNames };
    const svelte = await page.evaluate((cfg) => window.runSvelte(cfg), { ...base, projectId: "svelte-adapter", value: "svelte-edit" });
    const vue = await page.evaluate((cfg) => window.runVue(cfg), { ...base, projectId: "vue-adapter", value: "vue-edit" });
    return { svelte, vue };
  },
});

/** One binding's five checks: it read the checkout, tracked the pending edit, cleared it on commit, and the live head
 *  advanced with the edited value — the whole offline-editing loop driven through the binding's reactive surface. */
function checksFor(label, r, value) {
  return [
    [`${label}: the binding read the checked-out base (== shared version, no pending)`,
      r?.afterCheckout?.baseVersion === r?.sharedVersion && r?.afterCheckout?.hasPending === false],
    [`${label}: recording an edit surfaced 1 pending op, base unchanged`,
      r?.afterEdit?.pending === 1 && r?.afterEdit?.hasPending === true && r?.afterEdit?.baseVersion === r?.sharedVersion],
    [`${label}: commitWithRebase committed (phase=commit, COMMITTED)`,
      r?.commit?.phase === "commit" && r?.commit?.commit?.status === "COMMITTED"],
    [`${label}: the binding cleared pending and advanced its base past the shared version`,
      r?.afterCommit?.pending === 0 && r?.afterCommit?.baseVersion && r.afterCommit.baseVersion !== r.sharedVersion],
    [`${label}: the live server head advanced with the edited value`,
      r?.head?.version === r?.afterCommit?.baseVersion && r?.head?.title === value],
  ];
}

const checks = [...checksFor("Svelte", result.svelte, "svelte-edit"), ...checksFor("Vue", result.vue, "vue-edit")];
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 10;
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 10. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
  exitCode = 1;
}
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) console.log("\nresult:\n" + JSON.stringify(result, null, 2).slice(0, 2500));
console.log(
  exitCode === 0
    ? `\nframework-adapter live exercise: ${checks.length}/${checks.length} checks pass — the Svelte workspaceStore and the\n` +
        "Vue useWorkspace bindings each drove the real J2CL engine in a Web Worker against a live Vellum server through\n" +
        "their own reactive surface (subscribe / refs), tracking a real checkout → edit → commit that advanced the live\n" +
        "head with the edited value — closing the real-browser coverage gap the example SPA already covers for React ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
