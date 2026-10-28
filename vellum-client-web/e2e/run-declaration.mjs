/**
 * The **declaration publish path** against a live server, from real Chromium.
 *
 * Partition-scoped reads shipped in four steps and were dormant on every running server: nothing could publish
 * the fragmenting half of a declaration, so `declarationFingerprint` was always empty, every store declined
 * every scoped read before loading anything, and every snapshot was stamped "no declaration". The publish route
 * closed that, and the ledger then recorded what the route's browser half still owed: it was proven **in shape
 * and not in traffic** — five wire-shape tests against a mock, with every live assertion in Java. This is the
 * traffic.
 *
 *   node vellum-client-web/e2e/run-declaration.mjs
 *
 * The real server serves the test page same-origin (`VELLUM_UI_DIR`), so there is no proxy and no J2CL engine:
 * this exercises the online client against real HTTP, which is exactly the surface the route added.
 *
 * <h2>Why the ordering is the exercise</h2>
 *
 * Any one of these calls can be made to look right on its own. What cannot be faked is the sequence: unscoped
 * before the publish, scoped after a commit under it, **and the pre-declaration version still unscoped** —
 * because an assignment is computed where a snapshot is stored, so publishing does not reach back. A server
 * that answered scoped reads by walking the project would pass the middle check and fail that one.
 *
 * Prerequisites (self-skips, exit 2, if absent): a JDK; the standalone server dist
 * (`mvn -pl repository-dist -am package`); Playwright's Chromium.
 */
import { build } from "esbuild";
import { execSync } from "node:child_process";
import { existsSync, mkdtempSync, writeFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";
import { SKIP, requirePrereqs, resolveHeadlessShell, startServer } from "./harness.mjs";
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

// The freshness guards: this tier reads the server dist, and a dist built before the route existed would
// answer `no route: POST …` — which reads as a client bug. `reads` is empty because the only dist this needs
// is `vellum-client-web`'s own, rebuilt two lines below.
requirePrereqs();

console.log("building client dist + the declaration test page…");
execSync("npx tsc -p tsconfig.json", { cwd: CLIENT, stdio: "inherit" });
const siteDir = mkdtempSync(join(tmpdir(), "vellum-declaration-"));
await build({
  entryPoints: [join(HERE, "declaration.browser.ts")],
  bundle: true, format: "iife", platform: "browser", outfile: join(siteDir, "main.js"),
});
writeFileSync(join(siteDir, "index.html"),
  '<!doctype html><meta charset="utf-8"><title>declaration</title><script src="/main.js"></script>');

const P = "catalogue";
const CONTAINMENT = "releases,contains";
const FRAGMENTING = "releases";
// A non-root member, so the server has to name the real root rather than echo what it was asked for.
const MEMBER = "r1-t1";
const ROOT = "release-1";
const SNAPSHOT_ELEMENTS = 10; // the catalogue, 3 releases, 6 tracks
const PARTITION_MEMBERS = 3; // release-1 and its two tracks

/**
 * Two server settings, and **both were found by this tier failing** rather than reasoned out in advance. Each
 * removes a documented limitation that would otherwise make every positive check here answer the negative, and
 * neither is incidental:
 *
 * `VELLUM_DB_URL` — a **JDBC store, because the in-memory one cannot scope at all.** `PartitionScopedReads` is
 * a probe precisely so a provider that cannot serve a scoped read declines instead of guessing, and its
 * docstring says "an in-memory provider holding decoded versions can satisfy none of it": the capability needs
 * a FORMAT_5 blob with a stored partitioning, and the in-memory store holds decoded versions. So the
 * **standalone default server cannot serve a scoped read however it is declared** — the first run of this tier
 * published a declaration successfully and still got `scoped: false`, from a server whose banner says
 * "standalone, in-memory". H2 ships in the dist's `lib/`, so pointing at a real store costs one env var and is
 * also the more honest deployment shape: a node that can scope is a node with a database.
 *
 * `VELLUM_SNAPSHOT_INTERVAL=1` — so every version carries a snapshot. A scoped read is index-based and only a
 * snapshot has an index, so at the shipped default of 5 the branch head is a delta four times in five. The Java
 * fixture for the same exercise sets interval 1 and says the same thing. **Both limitations are real**; they are
 * removed here because this tier is about the verb, and they are recorded in the design note as the deployment
 * conditions a scoped read needs.
 */
const server = await startServer({
  VELLUM_UI_DIR: siteDir,
  VELLUM_DB_URL: "jdbc:h2:mem:declaration-e2e;DB_CLOSE_DELAY=-1",
  VELLUM_SNAPSHOT_INTERVAL: "1",
});
console.log(`server ${server.serverUrl} serving the test page + API (one origin), H2 store, snapshot interval 1`);

let result;
const browser = await chromium.launch({ executablePath: resolveHeadlessShell(), args: ["--no-sandbox"] });
try {
  const page = await browser.newPage();
  page.on("pageerror", (e) => console.log("[pageerror]", e.message));
  page.on("console", (m) => console.log("[page]", m.text()));
  await page.goto(server.serverUrl + "/");
  result = await page.evaluate((cfg) => window.runDeclaration(cfg), {
    serverUrl: server.serverUrl, username: "e2e", password: "e2epass",
    projectId: P, branch: "trunk", member: MEMBER, expectedRoot: ROOT,
    containment: CONTAINMENT, fragmenting: FRAGMENTING,
  });
} finally {
  await browser.close();
  server.kill();
  rmSync(siteDir, { recursive: true, force: true });
}

const checks = [
  ["a project shared through /share has no declaration (`declared: false`)",
    result?.before?.declared === false],
  ["and so a scoped read of it declines (`scoped: false`) — the dormancy, from a browser",
    result?.unscoped?.scoped === false],
  ["publishing returns both halves as stored",
    result?.published?.declared === true
      && result.published.containment === CONTAINMENT && result.published.fragmenting === FRAGMENTING],
  ["and a GET reads the same two halves back",
    result?.readBack?.declared === true
      && result.readBack.containment === CONTAINMENT && result.readBack.fragmenting === FRAGMENTING],
  ["after one commit under the declaration the same member scopes (`scoped: true`)",
    result?.scoped?.scoped === true],
  ["the response names the partition's real root, not the member that was asked for",
    result?.scoped?.root === ROOT && MEMBER !== ROOT],
  [`the fragment is the partition and not the project (${PARTITION_MEMBERS} of ${SNAPSHOT_ELEMENTS} elements)`,
    result?.scoped?.members === PARTITION_MEMBERS
      && result?.scoped?.snapshotElementCount === SNAPSHOT_ELEMENTS],
  ["the version committed BEFORE the publish still declines — publishing does not re-partition history",
    result?.historical?.scoped === false],
  ["retracting one half retracts the declaration (`declared: false`)",
    result?.retracted?.declared === false],
  ["and a commit after the retraction scopes no longer",
    result?.afterRetraction?.scoped === false],
];

console.log("\n=== assertions ===");
// A count nobody reads is not a check: a truncated list reports a shorter green, which is indistinguishable
// from a pass to anything reading the exit code. MINIMUM is the count this exercise had when the floor was
// written — adding checks never trips it, losing them does. Raise it deliberately; never lower it to match a
// loss.
const MINIMUM = 10;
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
  console.log("\nresult:\n" + JSON.stringify(result, null, 2), "\nserver tail:\n" + server.logTail());
}
console.log(
  exitCode === 0
    ? `\ndeclaration publish path: ${checks.length}/${checks.length} checks pass — real Chromium against the real\n`
        + "Vellum server took a project from undeclared and unscoped, published both halves of a declaration over\n"
        + "the route, committed under it, and read one partition back by a non-root member — while the version\n"
        + "committed before the publish still declined, and a retraction returned later commits to unscoped. The\n"
        + "browser half of the publish path is now proven in traffic rather than only in shape ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the published number meets the number that ran.
assertDeclaredCount(checks.length);
process.exit(exitCode);
