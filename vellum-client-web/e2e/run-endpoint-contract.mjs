/**
 * Tier: the sync-endpoint conformance contract against a **live** server.
 *
 * The same `ENDPOINT_CONTRACT` the in-memory server is held to in `vellum-testkit-web`, run here through the
 * production `RepositoryEndpoint` over real HTTP. Two bindings of one list: a contract only the fake runs is a
 * contract that cannot notice the real client drifting away from it, which is how `RepositoryEndpoint` came to be
 * missing `history` while every fake had it.
 */
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { runHarness } from "./harness.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));

const results = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: join(HERE, "endpoint-contract.browser.ts") }],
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
for (const { name, ok, error } of results) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) {
    console.log(`      ${error}`);
    exitCode = 1;
  }
}
console.log(
  exitCode === 0
    ? `\nendpoint contract (live RepositoryEndpoint): ${results.length}/${results.length} checks pass — the same list\n` +
        "the in-memory server is held to in vellum-testkit-web, so a capability only one of them has now fails ✓"
    : "\nFAILED",
);
process.exit(exitCode);
