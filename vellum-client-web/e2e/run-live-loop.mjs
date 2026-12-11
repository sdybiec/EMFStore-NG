/**
 * The real-browser + live-server exercise for the offline-first client loop (ADR 0015 phase 2 — the one thing the Node
 * harnesses cannot verify). Over the shared {@link ./harness.mjs} scaffolding (build assets → launch the real Vellum
 * server → serve a single origin → Chromium), it drives `live-loop.browser.ts`: login + share, then a transpiled
 * `WorkspaceHost` in a real Web Worker over the real OPFS pending log + IndexedDB snapshot store + `fetch` transport —
 * open → record → commit (to the live server) → update, then a worker restart to prove crash recovery — and asserts.
 *
 *   node vellum-client-web/e2e/run-live-loop.mjs
 *
 * Prerequisites (skips with a clear message if absent — not a failure): a JDK on PATH; the standalone server dist
 * (`mvn -pl repository-dist -am package`); the transpiled merge-core bundle
 * (`mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package`); and Playwright's Chromium.
 */
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { runHarness } from "./harness.mjs";
import { assertDeclaredCount } from "../declared-count.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));

const result = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: join(HERE, "live-loop.browser.ts") }],
  async drive({ browser, origin, bundleNames }) {
    const page = await browser.newPage();
    page.on("console", (m) => console.log("[page]", m.text()));
    page.on("pageerror", (e) => console.log("[pageerror]", e.message));
    await page.goto(origin + "/");
    return page.evaluate((cfg) => window.liveLoop(cfg), {
      serverUrl: origin,
      username: "e2e",
      password: "e2epass",
      projectId: "e2e-proj",
      branch: "trunk",
      workerUrl: "/worker.bundle.js",
      bundleScripts: bundleNames,
    });
  },
});

const eq = (a, b) => JSON.stringify(a) === JSON.stringify(b);
const checks = [
  ["share (RepositoryEndpoint) created the project on the live server", typeof result.baseVersion === "string" && result.baseVersion.length > 0],
  ["checkout materialized the shared base version from the server", result.checkoutVersion === result.baseVersion],
  ["checkout returned the server's state (title=orig)", JSON.stringify(result.checkoutProject).includes("orig")],
  ["commit accepted by the live server (COMMITTED)", result.commit?.status === "COMMITTED"],
  ["commit advanced the base version", result.commit?.version && result.commit.version !== result.baseVersion],
  ["server head == the committed version", result.head?.version === result.commit?.version],
  ["update is UP_TO_DATE after commit", result.update?.status === "UP_TO_DATE"],
  ["checkout-recover preserved the uncommitted edit across the restart", eq(result.pendingAfter, result.pendingBefore) && Array.isArray(result.pendingAfter) && result.pendingAfter.length === 1],
  ["recovered base == the committed version", result.baseAfter === result.commit?.version],
  ["recovered working state has the uncommitted edit", JSON.stringify(result.projectAfter).includes("uncommitted")],
  ["forced NDJSON streaming commit (POST /commit-stream) accepted by the live server", typeof result.streamCommit?.version === "string" && result.streamCommit.version.length > 0 && result.streamCommit.version !== result.head?.version],
  ["streaming commit advanced the live server head", result.headAfterStream?.version === result.streamCommit?.version],
  ["idempotent commit (X-Idempotency-Key) created a new version the first time", typeof result.idem1?.version === "string" && result.idem1.version !== result.headAfterStream?.version && result.headAfterIdem1?.version === result.idem1?.version],
  ["retry with the SAME idempotency key returned the SAME version (server de-duplicated, spec §14.3)", result.idem2?.version === result.idem1?.version],
  ["the duplicate commit did NOT advance the live server head (exactly-once)", result.headAfterIdem2?.version === result.idem1?.version],
  ["commitWithRebase started from a STALE base (behind the live head)", result.rebaseBaseBefore === result.commit?.version && result.rebaseBaseBefore !== result.headAfterIdem2Version],
  ["commitWithRebase committed after the rebase (phase=commit, COMMITTED)", result.rebase?.phase === "commit" && result.rebase?.commit?.status === "COMMITTED"],
  ["commitWithRebase advanced the live server head past the stale base", result.headAfterRebase?.version === result.rebase?.commit?.version && result.headAfterRebase?.version !== result.rebaseBaseBefore],
  ["commitWithRebase rebased the local base onto the committed head and cleared pending", result.rebaseBaseAfter === result.rebase?.commit?.version && Array.isArray(result.rebasePending) && result.rebasePending.length === 0],
  // The condition the client's commit-time step exists for, shown on this server rather than assumed: a package that
  // deletes an element something still cites is ACCEPTED, and head then names an element that is not there. If the
  // server ever refuses this, the check fails and says so — and the client step becomes a courtesy, not a need.
  ["the live server accepts a delete that leaves a reference behind, and head then cites a missing element",
    typeof result.rawDelete?.version === "string" && !result.afterRawDelete?.ids?.includes("note-raw") && result.afterRawDelete?.cited?.includes("note-raw")],
  ["the same careless delete through the client is COMMITTED with the reference removed (no merge involved)",
    result.clientDelete?.status === "COMMITTED" && !result.afterClientDelete?.ids?.includes("note-client") && !result.afterClientDelete?.cited?.includes("note-client")],
  // Not the commit-time step's doing: that removes only edges to what its own batch deletes. The update that brought
  // the raw delete in ran the merge, which removes what an incoming delete orphans and leaves the removal pending, so
  // the next commit carried it. Any client that updates repairs a head another writer left dangling.
  ["head cites nothing missing afterwards: the reference the raw delete left went with the client's next commit too",
    eq(result.afterClientDelete?.cited, [])],
  ["the workspace holds what the server holds afterwards, with nothing pending: the removal was recorded, not only sent",
    eq(result.workspaceAfterClientDelete, result.afterClientDelete) && eq(result.pendingAfterClientDelete, [])],
];
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 19;
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 19. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
  exitCode = 1;
}
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) console.log("\nresult:\n" + JSON.stringify(result, null, 2).slice(0, 2000));
// The dump above stops at 2000 characters, which is before the last step's fields; a failure there needs them.
if (exitCode !== 0) {
  const { rawDelete, afterRawDelete, clientDelete, afterClientDelete, workspaceAfterClientDelete, pendingAfterClientDelete } = result;
  console.log("\nthe delete steps:\n" + JSON.stringify({ rawDelete, afterRawDelete, clientDelete, afterClientDelete, workspaceAfterClientDelete, pendingAfterClientDelete }));
}
console.log(
  exitCode === 0
    ? `\nreal-browser live-server exercise: ${checks.length}/${checks.length} checks pass — the transpiled engine ran in Chromium over real\n` +
        "OPFS + IndexedDB, shared + checked out from the live Vellum server, committed to it (buffered), recovered its\n" +
        "uncommitted work across a restart (checkout-recover, no clobber), streamed an NDJSON commit the live server\n" +
        "accepted, proved exactly-once commit recovery — a retry with the same X-Idempotency-Key de-duplicated to\n" +
        "the same version (spec §14.3) — and drove the commit-first commitWithRebase recovery path from a stale base\n" +
        "through a real HTTP 409 → reconcile → retry, landing COMMITTED on the live head (spec §7.1) — and\n" +
        "committed a delete that left a reference behind with the reference removed, on a server shown to accept one ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
