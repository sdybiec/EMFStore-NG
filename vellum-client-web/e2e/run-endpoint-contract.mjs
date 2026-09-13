/**
 * Tier: the sync-endpoint conformance contract against a **live** server.
 *
 * The same `ENDPOINT_CONTRACT` the in-memory server is held to in `vellum-testkit-web`, run here through the
 * production `RepositoryEndpoint` over real HTTP. Two bindings of one list: a contract only the fake runs is a
 * contract that cannot notice the real client drifting away from it, which is how `RepositoryEndpoint` came to be
 * missing `history` while every fake had it.
 *
 * The server is launched with **two users**, because the contract's contention checks need someone else: a `sync`
 * lock is exclusive to an owner and the server takes that owner from the authenticated session, so a lock refusal,
 * and a commit blocked by someone else's lock, are unreachable from a single session. `ada` is that someone; the
 * browser binding grants it `WRITER` on each project the contract shares.
 *
 *   node vellum-client-web/e2e/run-endpoint-contract.mjs
 */
import { execSync } from "node:child_process";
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
  pages: [{ path: "/main.bundle.js", entry: join(HERE, "endpoint-contract.browser.ts") }],
  // The contract's second client. `e2e` is the subject; `ada` is who it contends with.
  serverEnv: { VELLUM_USERS: "e2e:e2epass,ada:adapass" },
  async drive({ browser, origin }) {
    const ctx = await browser.newContext();
    const page = await ctx.newPage();
    page.on("pageerror", (e) => console.log("[pageerror]", e.message));
    await page.goto(origin + "/");
    const out = await page.evaluate((o) => window.runEndpointContract(o), origin);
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
const MINIMUM = 30;
if (results.length !== expected) {
  console.log(`\nFAILED: the contract holds ${expected} checks but ${results.length} ran`);
  exitCode = 1;
} else if (expected < MINIMUM) {
  console.log(
    `\nFAILED: only ${expected} checks in ENDPOINT_CONTRACT (expected at least ${MINIMUM}) — this is almost`
      + " certainly a stale ../../vellum-testkit-web/dist; rebuild it with `npm --prefix ../../vellum-testkit-web run build`",
  );
  exitCode = 1;
}

console.log(
  exitCode === 0
    ? `\nendpoint contract (live RepositoryEndpoint, two sessions): ${results.length}/${expected} checks pass — the\n`
        + "same list the in-memory server is held to in vellum-testkit-web, so a capability only one of them has, or\n"
        + "a behaviour only one of them gets right, now fails ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(results.length);
process.exit(exitCode);
