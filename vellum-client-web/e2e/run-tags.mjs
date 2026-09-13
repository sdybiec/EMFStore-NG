// Live round-trip for the tag write path: mock fetch cannot tell us the server accepts these.
import { runHarness } from "./harness.mjs";
import { assertDeclaredCount } from "../declared-count.mjs";
const r = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: new URL("./tags.browser.ts", import.meta.url).pathname }],
  async drive({ browser, origin }) {
    const ctx = await browser.newContext();
    const page = await ctx.newPage();
    page.on("pageerror", (e) => console.log("[pageerror]", e.message));
    await page.goto(origin + "/");
    const out = await page.evaluate((o) => window.tagsProbe(o), origin);
    await ctx.close();
    return out;
  },
});
const checks = [
  ["a project with no tags reads as an empty map", JSON.stringify(r.empty) === "{}"],
  ["tag() attaches a name to a version", r.afterTag?.["v2.0"] === r.head],
  ["the tagged name appears on the version's own history row", (r.rowTags ?? []).includes("v2.0")],
  ["a name with URL-significant characters round-trips through the query string", r.afterOdd?.[r.oddName] === r.head],
  ["removeTag() reports true for a name that existed", r.removedExisting === true],
  ["removeTag() reports false for one that never did", r.removedAbsent === false],
  ["the removed tag is gone from the map", r.afterRemove?.["v2.0"] === undefined],
];
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 7;
let code = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 7. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
  code = 1;
}
for (const [n, ok] of checks) { console.log(`${ok ? "PASS" : "FAIL"}  ${n}`); if (!ok) code = 1; }
if (code) console.log(JSON.stringify(r, null, 2).slice(0, 1500));
console.log(code ? "\nFAILED" : `\ntag write path: ${checks.length}/${checks.length} checks pass against a live server ✓`);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(code);
