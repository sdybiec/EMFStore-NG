/**
 * The framework-adapter **online-binding** real-browser + live-server exercise (ADR 0015 phase 3/4). `run-adapters-live`
 * covers the offline-editing binding; this covers the realtime ones — the project catalog, the version-event SSE stream,
 * and the presence WebSocket — for the **Svelte** (`projectsStore` / `versionEventsStore` / `presenceStore`) and **Vue**
 * (`useProjects` / `useVersionEvents` / `usePresence`) adapters (React's are already proven live via the example SPA).
 *
 * The real Vellum server serves a tiny test page **same-origin** (`VELLUM_UI_DIR`) with events + presence on, so the SSE
 * stream and the presence WebSocket upgrade work without a proxy. In real Chromium each binding is read through its own
 * reactive surface: it lists the seeded catalog, opens the SSE stream and sees a real commit arrive as a version event,
 * and opens the presence channel. No J2CL engine / worker — these bindings are pure online client, no offline engine.
 *
 *   node vellum-client-web/e2e/run-adapters-online.mjs
 *
 * Prerequisites (self-skips, exit 2, if absent): a JDK; the standalone server dist (`mvn -pl repository-dist -am
 * package`); Playwright's Chromium; and the two adapter packages' installed node_modules (`svelte` / `vue`).
 */
import { build } from "esbuild";
import { execSync } from "node:child_process";
import { existsSync, mkdtempSync, writeFileSync, rmSync, readdirSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";
import { startServer, SKIP } from "./harness.mjs";
import { VellumClient } from "../dist/index.js";
import { assertDeclaredCount } from "../declared-count.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLIENT = resolve(HERE, "..");
const REPO = resolve(CLIENT, "..");
const SERVER_DIST = join(REPO, "repository-dist/target/vellum-server");

function skip(msg) {
  console.log(`SKIP: ${msg}`);
  process.exit(SKIP);
}

try {
  execSync("java -version", { stdio: "ignore" });
} catch {
  skip("no `java` on PATH");
}
if (!existsSync(join(SERVER_DIST, "lib"))) skip("no server dist — run `mvn -pl repository-dist -am package`");
for (const [pkg, dep] of [["vellum-svelte-web", "svelte"], ["vellum-vue-web", "vue"]]) {
  if (!existsSync(join(REPO, pkg, "node_modules", dep))) skip(`${pkg} deps not installed — run \`npm --prefix ${pkg} install\` (needs ${dep})`);
}

// Build the client dist (the entry imports it) and bundle the test page into a temp site dir the server serves at "/".
console.log("building client dist + the online-adapter test page…");
execSync("npx tsc -p tsconfig.json", { cwd: CLIENT, stdio: "inherit" });
const siteDir = mkdtempSync(join(tmpdir(), "vellum-adapters-online-"));
await build({ entryPoints: [join(HERE, "adapters-online.browser.ts")], bundle: true, format: "iife", platform: "browser", outfile: join(siteDir, "main.js") });
writeFileSync(join(siteDir, "index.html"), '<!doctype html><meta charset="utf-8"><title>adapters-online</title><script src="/main.js"></script>');

const CATALOG = ["catalog-1", "catalog-2", "svelte-live", "vue-live"];

const server = await startServer({ VELLUM_UI_DIR: siteDir, VELLUM_EVENTS_ENABLED: "true", VELLUM_PRESENCE_ENABLED: "true" });
const seed = VellumClient.open(server.serverUrl);
await seed.login("e2e", "e2epass");
for (const p of CATALOG) await seed.endpoint.share(p, BASE(), { author: "e2e", timestamp: null, message: "init" });
console.log(`server ${server.serverUrl} serving the test page + API (one origin), events + presence on\nseeded ${CATALOG.join(", ")}`);

function BASE() {
  return {
    elements: [{ id: "book", type: "Book", attributes: { title: { k: "s", v: "orig" } }, references: {}, maps: {}, featureMaps: {}, multiAttributes: {} }],
  };
}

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

const browser = await chromium.launch({ executablePath: headShell(), args: ["--no-sandbox"] });
const result = {};
try {
  const page = await browser.newPage();
  page.on("pageerror", (e) => console.log("[pageerror]", e.message));
  page.on("console", (m) => console.log("[page]", m.text()));
  await page.goto(server.serverUrl + "/");
  const base = { serverUrl: server.serverUrl, username: "e2e", password: "e2epass", branch: "trunk", expectProjects: ["catalog-1", "catalog-2"] };
  result.svelte = await page.evaluate((cfg) => window.runSvelteOnline(cfg), { ...base, eventsProject: "svelte-live" });
  result.vue = await page.evaluate((cfg) => window.runVueOnline(cfg), { ...base, eventsProject: "vue-live" });
} finally {
  await browser.close();
  server.kill();
  rmSync(siteDir, { recursive: true, force: true });
}

/** One adapter's three online bindings: catalog listed, SSE delivered a real commit as a version event, presence WS open. */
function checksFor(label, r) {
  const listed = Array.isArray(r?.projects) && ["catalog-1", "catalog-2"].every((p) => r.projects.includes(p));
  return [
    [`${label}: the projects binding listed the seeded catalog (>= 4, incl. catalog-1/2)`, listed && r.projects.length >= 4],
    [`${label}: the version-event stream opened and delivered a real commit as an event`,
      typeof r?.eventVersion === "string" && r.eventVersion.length > 0 && r.eventVersion === r.commitVersion],
    [`${label}: the presence channel (WebSocket) connected`, r?.presenceStatus === "open"],
  ];
}

const checks = [...checksFor("Svelte", result.svelte), ...checksFor("Vue", result.vue)];
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 6;
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 6. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
  exitCode = 1;
}
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) console.log("\nresult:\n" + JSON.stringify(result, null, 2), "\nserver tail:\n" + server.logTail());
console.log(
  exitCode === 0
    ? `\nframework-adapter online exercise: ${checks.length}/${checks.length} checks pass — the Svelte and Vue online\n` +
        "bindings (projects catalog, version-event SSE, presence WebSocket) each ran against the real Vellum server in\n" +
        "real Chromium through their own reactive surface: listing the catalog, seeing a live commit arrive over SSE, and\n" +
        "opening the presence WebSocket — closing the real-browser coverage the example SPA already gives React ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
