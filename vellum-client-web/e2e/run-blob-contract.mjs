/**
 * Tier: the **blob transport** conformance contract against a live server.
 *
 * `BLOB_CONTRACT` — the seam attachments travel over (`POST /blobs`, `GET /blobs/{hash}`, spec §14.6) — driven
 * through the production `transportBlobs`. The other binding holds `MemoryBlobStore` to the same list under vitest.
 *
 * The server is started with `VELLUM_BLOB_DIR` pointing at a fresh temp directory, because the standalone server
 * routes the blob endpoints only when a blob store is wired. Without it every upload comes back `no route: POST
 * /blobs` — which is exactly the state the browser's whole attachment feature shipped into until that key existed.
 *
 *   node vellum-client-web/e2e/run-blob-contract.mjs
 */
import { execSync } from "node:child_process";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { runHarness } from "./harness.mjs";
import { assertDeclaredCount } from "../declared-count.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const TESTKIT = resolve(HERE, "../../vellum-testkit-web");

// The one artifact this tier consumes that the harness does not build. It is the *contract itself*, so a stale copy
// would run an old list of checks and report a green that describes nothing in the working tree — the same failure
// mode the freshness guards exist for, at the one place they do not reach. Building it is cheaper than detecting it.
console.log("building the testkit (the contract this tier runs)…");
execSync("npx tsc -p tsconfig.json", { cwd: TESTKIT, stdio: "inherit" });

const { expected, results } = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: join(HERE, "blob-contract.browser.ts") }],
  // The blob endpoints are routed only when the server has a store; a fresh directory per run keeps the
  // deduplication checks honest, since a store carried over from a previous run would already hold the content.
  serverEnv: { VELLUM_BLOB_DIR: mkdtempSync(join(tmpdir(), "vellum-blob-contract-")) },
  async drive({ browser, origin }) {
    const ctx = await browser.newContext();
    const page = await ctx.newPage();
    page.on("pageerror", (e) => console.log("[pageerror]", e.message));
    await page.goto(origin + "/");
    const out = await page.evaluate((o) => window.runBlobContract(o), origin);
    await ctx.close();
    return out;
  },
});

console.log("\n=== assertions ===");
let exitCode = 0;
for (const { name, ok, ms, error } of results) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}${ms === undefined ? "" : `  (${ms}ms)`}`);
  if (!ok) {
    console.log(`      ${error}`);
    exitCode = 1;
  }
}

// Anti-vacuity: the page reports how many checks the contract holds as well as how many it ran, so a binding that
// returned early — or a stale testkit build carrying a shorter list — is a failure rather than a shorter green run.
// A tier that reports "n/n pass" cannot tell you that n went down.
const MINIMUM = 8;
if (results.length !== expected) {
  console.log(`\nFAILED: the contract holds ${expected} checks but ${results.length} ran`);
  exitCode = 1;
} else if (expected < MINIMUM) {
  console.log(
    `\nFAILED: only ${expected} checks in BLOB_CONTRACT (expected at least ${MINIMUM}) — this is almost`
      + " certainly a stale ../../vellum-testkit-web/dist; rebuild it with `npm --prefix ../../vellum-testkit-web run build`",
  );
  exitCode = 1;
}

console.log(
  exitCode === 0
    ? `\nblob contract (live transportBlobs): ${results.length}/${expected} checks pass — the same list\n`
        + "MemoryBlobStore is held to in vellum-testkit-web, so the content address the browser computes and the one\n"
        + "the server files bytes under are now proven to be the same function ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(results.length);
process.exit(exitCode);
