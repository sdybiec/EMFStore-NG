/**
 * Tier: the **realtime** conformance contract against a live server.
 *
 * `REALTIME_CONTRACT` — the version-event SSE stream and the presence WebSocket (ADR 0015 phase 3, spec §14.5) —
 * driven through the production `VersionEventStream` and `PresenceSession` over the browser's real `EventSource`
 * and `WebSocket`. The other binding holds the same consumers to the same list over an in-memory double.
 *
 * This side is the only one that can prove the *wire format* is what the consumers expect: it is the only one that
 * goes through `text/event-stream` bytes and real WebSocket framing. In particular it is the only place the
 * server's named `revoked` frame is a real named SSE event rather than a double's imitation of one — and that frame
 * reached nobody until this contract was written.
 *
 * Both channels are opt-in on the server, so the run sets `VELLUM_EVENTS_ENABLED` and `VELLUM_PRESENCE_ENABLED`;
 * without them neither opens and every check fails for a reason that has nothing to do with the client.
 *
 *   node vellum-client-web/e2e/run-realtime-contract.mjs
 */
import { execSync } from "node:child_process";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { build } from "esbuild";
import { chromium } from "playwright";
import { requirePrereqs, resolveHeadlessShell, startServer } from "./harness.mjs";
import { assertDeclaredCount } from "../declared-count.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const TESTKIT = resolve(HERE, "../../vellum-testkit-web");

// This tier deliberately does not go through `runHarness` (see the WebSocket note below), and for a long time
// that also meant it skipped `requirePrereqs` — the prerequisite and **freshness** check every other live tier
// gets for free by calling `runHarness`. The effect was visible the first time the three sibling contract
// bindings refused to run against a stale server dist and this one cheerfully reported 11/11 against the same
// artifact: a confident, precise result about a tree that was not the one in front of you. Calling it explicitly
// is the whole fix; the guard was always exported.
requirePrereqs();

// The one artifact this tier consumes that the harness does not build: the contract itself. A stale copy would run
// an old list and report a green that describes nothing in the working tree.
console.log("building the testkit (the contract this tier runs)…");
execSync("npx tsc -p tsconfig.json", { cwd: TESTKIT, stdio: "inherit" });

// **The server serves the page itself** (`VELLUM_UI_DIR`), rather than the shared harness's reverse proxy, so this
// tier runs the *same-origin* deployment: the browser's `Origin` on the presence upgrade is the server's own, which
// is the packaged-desktop shape and the one shape that needs no cross-origin allowlist.
//
// It is worth being precise about why, because the earlier answer here was wrong. This was long believed to be a
// forced choice — that the harness proxy drops WebSocket upgrades, "works from Node but not from Chromium". It does
// not: the proxy relays upgrades correctly, and the Chromium/Node asymmetry was the server's anti-CSWSH `Origin`
// check, which a Node client never trips because it sends no `Origin` at all. A Chromium socket aimed straight at
// the server, with no proxy in the path, was refused exactly the same way. the multi-process tier now runs presence through the
// proxy on a real `VELLUM_ALLOWED_ORIGINS` entry, so the two tiers cover the two deployments between them.
const ui = mkdtempSync(join(tmpdir(), "vellum-realtime-contract-"));
await build({
  entryPoints: [join(HERE, "realtime-contract.browser.ts")],
  outfile: join(ui, "main.bundle.js"),
  bundle: true, format: "iife", platform: "browser", target: "es2022", logLevel: "warning",
});
writeFileSync(join(ui, "index.html"),
  '<!doctype html><meta charset="utf-8"><title>realtime contract</title><script src="/main.bundle.js"></script>');

const server = await startServer({
  VELLUM_USERS: "e2e:e2epass,ada:adapass",
  VELLUM_UI_DIR: ui,
  // Both channels are opt-in on the server. Without these neither opens and every check fails for a reason that has
  // nothing to do with the client — the tier would be measuring its own configuration.
  VELLUM_EVENTS_ENABLED: "true",
  VELLUM_PRESENCE_ENABLED: "true",
});
const browser = await chromium.launch({ executablePath: resolveHeadlessShell(), args: ["--no-sandbox"] });
let expected = 0;
let results = [];
try {
  const ctx = await browser.newContext();
  const page = await ctx.newPage();
  page.on("pageerror", (e) => console.log("[pageerror]", e.message));
  await page.goto(server.serverUrl + "/");
  ({ expected, results } = await page.evaluate((o) => window.runRealtimeContract(o), server.serverUrl));
  await ctx.close();
} finally {
  await browser.close();
  server.kill();
}

console.log("\n=== assertions ===");
let exitCode = 0;
for (const { name, ok, ms, error } of results) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}${ms === undefined ? "" : `  (${ms}ms)`}`);
  if (!ok) {
    console.log(`      ${error}`);
    exitCode = 1;
  }
}

// Anti-vacuity: the page reports how many checks the contract holds as well as how many ran, so a binding that
// returned early — or a stale testkit build carrying a shorter list — fails rather than reporting a shorter green.
const MINIMUM = 10;
if (results.length !== expected) {
  console.log(`\nFAILED: the contract holds ${expected} checks but ${results.length} ran`);
  exitCode = 1;
} else if (expected < MINIMUM) {
  console.log(
    `\nFAILED: only ${expected} checks in REALTIME_CONTRACT (expected at least ${MINIMUM}) — this is almost`
      + " certainly a stale ../../vellum-testkit-web/dist; rebuild it with `npm --prefix ../../vellum-testkit-web run build`",
  );
  exitCode = 1;
}

console.log(
  exitCode === 0
    ? `\nrealtime contract (live EventSource + WebSocket): ${results.length}/${expected} checks pass — the same\n`
        + "list MemoryRealtimeServer is held to in vellum-testkit-web, over real SSE bytes and real WebSocket\n"
        + "frames, so a notice the server sends and the client never reads now fails ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(results.length);
process.exit(exitCode);
