/**
 * The reserved settings model in a real browser, against the real server (docs/design/reserved-settings-model.md).
 *
 * The merge rules the settings model added live in the Java `Merger`, and the browser runs that `Merger` transpiled:
 * so whether a browser honours a project's settings is a question about the bundle, which only a browser run can
 * answer. Over the shared harness, `project-settings.browser.ts` opens the transpiled engine in a real Web Worker over
 * real OPFS + IndexedDB, against a live server holding projects that carry settings, and this asserts what it saw:
 *
 * - a conflict on the settings themselves is settled by no named policy — not by `update`, `resolve` or
 *   `commitWithRebase` — and leaves the workspace as it was; `revert` is the only way out a browser has, because a
 *   browser answers conflicts with one rule for the whole merge and never as a person;
 * - the same shape of conflict on a domain attribute, in a project without settings, settles as it always did;
 * - a committed join decides a domain conflict ahead of the policy the browser passed;
 * - a committed key raises the conflict two adds of one isbn would otherwise not;
 * - a settings change the browser has not pushed does not decide its own sync;
 * - the server refuses a writer's settings push whole, accepts the writer's domain push, and refuses an admin's push
 *   that would leave two rules for one feature.
 *
 *   node vellum-client-web/e2e/run-project-settings.mjs
 *
 * Prerequisites as for every runner here (a JDK, the server dist, the transpiled engine bundle, Chromium); the
 * harness refuses a stale dist or bundle, which matters doubly here, since every rule asserted lives in one of them.
 */
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { runHarness } from "./harness.mjs";
import { assertDeclaredCount } from "../declared-count.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));

const r = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: join(HERE, "project-settings.browser.ts") }],
  serverEnv: { VELLUM_USERS: "e2e:e2epass,bob:bobpass" },
  async drive({ browser, origin, bundleNames }) {
    const page = await browser.newPage();
    page.on("console", (m) => console.log("[page]", m.text()));
    page.on("pageerror", (e) => console.log("[pageerror]", e.message));
    await page.goto(origin + "/");
    return page.evaluate((cfg) => window.projectSettings(cfg), {
      serverUrl: origin,
      workerUrl: "/worker.bundle.js",
      bundleScripts: bundleNames,
      branch: "trunk",
    });
  },
});

const { conflict, control, join: joined, key, unpushed, acl } = r;
const aborted = (u, n = 1) => u?.status === "ABORTED" && u?.decisionCount === n;
const namesRule = (inbox) =>
  JSON.stringify(inbox ?? []).includes("settings:rule:priority") && (inbox ?? []).length === 1;

const checks = [
  // a settings conflict, under every named policy the browser has
  ["settings conflict: update under PreferLocal aborts, with the one decision", aborted(conflict.update)],
  ["settings conflict: the inbox holds that decision, naming the rule", namesRule(conflict.inbox)],
  ["settings conflict: the workspace is untouched (local join MIN, base not advanced)",
    conflict.joinAfterUpdate === "MIN" && conflict.baseAfterUpdate === conflict.baseBefore],
  ["settings conflict: resolve under PreferIncoming aborts too, and still touches nothing",
    aborted(conflict.resolve) && conflict.joinAfterResolve === "MIN"],
  ["settings conflict: commitWithRebase stops at its update, aborted",
    conflict.rebase?.phase === "update" && aborted(conflict.rebase?.update)],
  ["settings conflict: nothing reached the server (its join is still the other side's AND)", conflict.serverJoin === "AND"],
  ["settings conflict: revert is the way out (then update merges, join AND, nothing pending)",
    conflict.pendingBeforeRevert === 1 && conflict.afterRevert?.status === "MERGED" && conflict.joinAfterRevert === "AND"],
  // the control: no settings, no difference from before
  ["control, no settings: PreferLocal settles the same shape of conflict on a domain attribute (keeps 5)",
    control.update?.status === "MERGED" && control.priority === 5],
  ["control, no settings: two books with one isbn merge cleanly", control.keyedUpdate?.status === "MERGED" && control.keyedUpdate?.decisionCount === 0],
  // committed rules in force
  ["committed join: MAX keeps 9 although the browser passed PreferLocal (5)", joined.update?.status === "MERGED" && joined.priority === 9],
  ["committed key: two books with one isbn is a hard conflict, the update aborts",
    aborted(key.update) && (key.inbox ?? []).length === 1],
  ["unpushed: the committed MAX decides (9), not the browser's unpushed MIN nor PreferIncoming (5)",
    unpushed.update?.status === "MERGED" && unpushed.priority === 9],
  ["unpushed: the browser's own settings edit is still there, pending", unpushed.localJoin === "MIN"],
  // the server's two rules, against the browser's wire client
  ["server: a writer's settings push is refused (ForbiddenError, ADMINISTER)",
    acl.writerSettings?.name === "ForbiddenError" && /ADMINISTER/.test(acl.writerSettings?.message ?? "")],
  ["server: a writer's push mixing a domain edit with a settings edit is refused whole, head unmoved",
    acl.writerMixed?.name === "ForbiddenError" && acl.headUnmoved === true],
  ["server: the writer's domain push alone is accepted", acl.writerDomain === null],
  ["server: an admin's push leaving two rules for one feature is refused (ValidationError)",
    acl.adminDuplicate?.name === "ValidationError" && /two rules for feature 'priority'/.test(acl.adminDuplicate?.message ?? "")],
  ["server: the admin's settings push is accepted and lands", acl.adminSettings === null && acl.serverJoin === "MIN"],
];

console.log("\n=== assertions ===");
// A floor, as every runner here carries: losing checks fails, adding them never does. Raise it deliberately.
const MINIMUM = 18;
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has ${MINIMUM}.`);
  exitCode = 1;
}
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) {
  const brief = JSON.stringify(r, (k, v) => (k === "mergedProject" || k === "mergedPending" ? "…" : v), 2);
  console.log("\nresult:\n" + brief.slice(0, 4000));
}
console.log(
  exitCode === 0
    ? `\nproject settings in a real browser: ${checks.length}/${checks.length} checks pass — the transpiled Merger in\n` +
        "Chromium left a settings conflict to nobody but a revert, kept the committed join, key and policy in force\n" +
        "over the browser's own policy and its unpushed edits, and the live server refused a writer's settings push\n" +
        "and a rule that would contradict another ✓"
    : "\nFAILED",
);
assertDeclaredCount(checks.length);
process.exit(exitCode);
