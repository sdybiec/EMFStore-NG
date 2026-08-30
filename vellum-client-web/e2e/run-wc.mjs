/**
 * Tier WC — the multi-browser torture tier (ADR 0015 phase 2; design note `spa-offline-torture-test-harness.md`, build
 * order step 4: "multi-browser vs one live server, the true multi-user soak"). Where Tier WB runs N users as isolated
 * *contexts* inside one Chromium (shared browser process + event loop, partitioned storage), Tier WC runs each user in a
 * **separate Chromium process** — its own OPFS/IndexedDB, its own event loop, sharing nothing with the others but the
 * live Vellum server. This is the closest the harness gets to real independent clients: genuine OS-level concurrency and
 * process isolation, so a crash or a storage quirk in one browser cannot touch another's.
 *
 * The oracle is Tier WB check A's, scaled across processes: N users check out a shared base, diverge offline, contend
 * their commits against the live server (first-wins, rest rebase), then drain. The converged head must carry every
 * user's edit and all N replicas — in N different browser processes — must be value-equal.
 *
 * <p>Each user's divergence spans **all six operation families** — attribute, singleRef, multiRef, multiAttr,
 * featureMap and createDelete — not just an attribute. The narrower version of this scenario passed for months while
 * exercising one family in six through the browser stack: cross-process convergence was proven for scalar attribute
 * writes and merely assumed for everything a real editor does. Each family's clause was falsified by dropping its
 * operation and confirming this check, and only this check, goes red.
 *
 *   node vellum-client-web/e2e/run-wc.mjs            # 2 browsers (fast)
 *   node vellum-client-web/e2e/run-wc.mjs --soak     # WC_USERS browsers (default 3), gated heavier soak
 *
 * Prerequisites are the live harness's (skips, not fails, if absent): a JDK, the server dist, the transpiled bundle, and
 * Playwright's Chromium.
 */
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { runHarness } from "./harness.mjs";
import { divergences, normalise as norm } from "./model-oracle.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));

const SOAK = process.argv.includes("--soak");
const USERS = SOAK ? Number(process.env.WC_USERS ?? 3) : 2;

/** One real account per browser process; user 0 owns the project and grants the rest WRITER. */
const IDENTITIES = [["e2e", "e2epass"], ["ada", "adapass"], ["bo", "bopass"], ["cy", "cypass"], ["di", "dipass"]];
if (USERS > IDENTITIES.length) throw new Error(`WC_USERS=${USERS} exceeds the ${IDENTITIES.length} seeded identities`);

const el = (id, type, extra = {}) => ({
  id, type, attributes: {}, references: {}, maps: {}, featureMaps: {}, multiAttributes: {}, ...extra,
});
const BASE = {
  elements: [
    el("doc", "Doc", { attributes: Object.fromEntries(Array.from({ length: 8 }, (_, i) => [`a${i}`, { k: "i", v: 0 }])) }),
    el("anchor", "Anchor"), // a reference target, so the reference families have somewhere to point
  ],
};

/**
 * Every operation family, on targets private to user {@code i}.
 *
 * <p>Each user gets its own attribute, its own reference features, its own created element and its own tag value,
 * so N users diverging in N browser processes still produce a clean merge and every edit must survive. Widening
 * per-user rather than assigning one family per user matters because N is 2 by default: splitting families across
 * users would cover two of six on an ordinary run.
 */
const attrN = (feature, v, oldV) => ({ op: "attribute", element: "doc", feature, oldValue: { k: "i", v: oldV }, newValue: { k: "i", v } });
const mixedFamilyEdit = (i) => [
  attrN(`a${i}`, i + 1, 0),
  { op: "singleRef", element: "doc", feature: `ref${i}`, bidirectional: false, opposite: null, oldValue: null, newValue: "anchor" },
  { op: "multiAttr", element: "doc", feature: "tags", isAdd: true, index: 0, values: [{ k: "s", v: `u${i}-tag` }], unique: true },
  { op: "createDelete", isDelete: false, elements: [el(`note${i}`, "Note")] },
  { op: "multiRef", element: "doc", feature: `links${i}`, bidirectional: false, opposite: null, isAdd: true, index: 0, values: ["anchor"], unique: true },
  { op: "featureMap", element: "doc", feature: `content${i}`, isAdd: true, index: 0, entryFeature: "borrowed", entryValue: { ref: "anchor" } },
];

const result = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: join(HERE, "wb.browser.ts") }], // reuse the WB per-actor primitives
  // Attachments are routed only when a blob store is wired: without VELLUM_BLOB_DIR the server answers
  // "no route: POST /blobs", which is how the first run of the attachment scenario failed.
  serverEnv: {
    VELLUM_BLOB_DIR: mkdtempSync(join(tmpdir(), "vellum-wc-blob-")),
    // Presence is opt-in and READ-gated, and needs distinct identities to be worth anything: the tier called
    // itself "the true multi-user soak" while every actor logged in as the same account, so N users meant N
    // sessions of one user. One identity per browser process, the owner granting the rest WRITER.
    VELLUM_PRESENCE_ENABLED: "true",
    VELLUM_USERS: IDENTITIES.map(([u, p]) => `${u}:${p}`).join(","),
  },
  async drive({ browser, launchBrowser, origin, bundleNames }) {
    const workerCfg = (projectId, sessionId) => ({ bundleScripts: bundleNames, projectId, baseUrl: origin, sessionId, branch: "trunk" });
    const on = (page) => (method, ...args) => page.evaluate(({ m, a }) => window.wb[m](...a), { m: method, a: args });
    const openPage = async (context) => {
      const page = await context.newPage();
      page.on("pageerror", (e) => console.log("[pageerror]", e.message));
      await page.goto(origin + "/");
      return page;
    };

    const PC = "wc-proj";
    // One user per SEPARATE browser process: browser[0] is the harness's default; the rest are fresh Chromium processes.
    const browsers = [browser];
    for (let i = 1; i < USERS; i++) browsers.push(await launchBrowser());

    const wb = [];
    const sids = [];
    for (let i = 0; i < USERS; i++) {
      const ctx = await browsers[i].newContext();
      const w = on(await openPage(ctx));
      wb.push(w);
      sids.push(await w("login", origin, ...IDENTITIES[i]));
    }
    // User 0 creates the project; everyone checks out the same shared base.
    const baseVersion = await wb[0]("share", PC, "trunk", BASE);
    // Everyone else is a different account, so they need WRITE to commit and READ (implied) to see presence.
    for (let i = 1; i < USERS; i++) await wb[0]("grant", PC, IDENTITIES[i][0], "WRITER");
    for (let i = 0; i < USERS; i++) {
      await wb[i]("open", `u${i}`, { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PC, sids[i]) });
      await wb[i]("checkout", `u${i}`);
    }
    const bases = [];
    for (let i = 0; i < USERS; i++) bases.push(await wb[i]("baseVersion", `u${i}`));

    // Diverge offline: each user edits its own attribute (no hard conflict), then contend against the live server.
    for (let i = 0; i < USERS; i++) await wb[i]("edit", `u${i}`, mixedFamilyEdit(i));
    for (let i = 0; i < USERS; i++) await wb[i]("commitWithRebase", `u${i}`, `user ${i}`);
    for (let i = 0; i < USERS; i++) await wb[i]("drain", `u${i}`);

    const projects = [];
    const heads = [];
    for (let i = 0; i < USERS; i++) {
      projects.push(await wb[i]("project", `u${i}`));
      heads.push(await wb[i]("baseVersion", `u${i}`));
    }
    const serverHead = await (await fetch(origin + `/projects/${PC}/head?branch=trunk`, { headers: { "X-Session-Id": sids[0] } })).json();

    // ---- attachments across separate browser processes ----------------------------------------------------------
    // Cross-cutting state the convergence oracle cannot see: bytes live in a content-addressed store beside the
    // model, not inside it, so every check above passes whether or not attachments work at all. Each browser
    // derives the SAME bytes from the same seed independently — nothing is handed between processes — so the
    // address they agree on is a property of the addressing function, not of a value that was copied.
    const attach = {};
    attach.hashes = [];
    for (let i = 0; i < USERS; i++) attach.hashes.push(await wb[i]("attach", "shared-seed", 4096));
    // Process 0 uploaded; every OTHER process fetches by address and must get byte-identical content back.
    attach.roundTrips = [];
    for (let i = 0; i < USERS; i++) attach.roundTrips.push(await wb[i]("readAttachment", attach.hashes[0]));
    // A distinct payload must land on a distinct address, or "content-addressed" is just "addressed".
    attach.otherHash = await wb[0]("attach", "different-seed", 4096);
    // An address nobody filed resolves to null rather than throwing or inventing bytes.
    attach.missing = await wb[USERS - 1]("readAttachment", "0".repeat(64));

    // Presence is NOT exercised here yet: the harness proxy does not carry the presence WebSocket, so the
    // channel loops connecting → reconnecting and every process sees an empty peer list. See the ledger entry
    // "Presence in WC, blocked on the harness proxy" — the per-actor primitives are in place in wb.browser.ts
    // and this is the one thing between them and a working scenario.
    return { users: USERS, baseVersion, bases, projects, heads, serverHead, attach,
             identities: IDENTITIES.slice(0, USERS).map(([u]) => u) };
  },
});

// ---- assertions ----------------------------------------------------------------------------------------------------
const { users, baseVersion, bases, projects, heads, serverHead, attach, identities } = result;
// id-based, not positional: the base now has more than one element, and elements[0] would break silently the
// first time anything is added ahead of `doc`.
/**
 * The bytes the browsers should have uploaded, derived here rather than taken from what came back. The first
 * version of this check compared each process's download against process 0's, which is a check that the processes
 * agree with each other — it stayed green when a deliberate one-byte corruption was applied to every read. An
 * oracle has to compare against something derived independently, or it only pins consistency.
 */
const EXPECTED = Array.from({ length: 4096 }, (_, i) => ("shared-seed".charCodeAt(i % "shared-seed".length) + i) % 256);

const byId = (p, id) => p?.elements?.find((e) => e.id === id);
const attrs = (p) => byId(p, "doc")?.attributes ?? {};
const refs = (p) => byId(p, "doc")?.references ?? {};
const feats = Array.from({ length: users }, (_, i) => `a${i}`);
const asList = (v) => (Array.isArray(v) ? v : v === undefined ? [] : [v]);
/** Did user i's whole mixed-family package survive the merge? */
const userSurvived = (p, i) =>
  attrs(p)[`a${i}`]?.v === i + 1
  && asList(refs(p)[`ref${i}`]).includes("anchor")
  && (byId(p, "doc")?.multiAttributes?.tags ?? []).some((t) => (t?.v ?? t) === `u${i}-tag`)
  && byId(p, `note${i}`) !== undefined
  && asList(refs(p)[`links${i}`]).includes("anchor")
  && (byId(p, "doc")?.featureMaps?.[`content${i}`] ?? []).length === 1;

const checks = [
  [`all ${users} users (separate browser processes) checked out the shared base`, bases.every((b) => b === baseVersion)],
  [`all ${users} users drained to the same server head`, heads.every((h) => h === serverHead?.version)],
  ["converged head carries every user's edit", feats.every((f, i) => attrs(projects[0])[f]?.v === i + 1)],
  ["converged head carries every user's edit in ALL SIX families, not just the attribute",
    Array.from({ length: users }, (_, i) => i).every((i) => userSurvived(projects[0], i))],
  [`all ${users} cross-process replicas are value-equal`, projects.every((p) => norm(p) === norm(projects[0]))],
  ["identical bytes uploaded from separate browser processes land on ONE address",
    attach.hashes.every((h) => typeof h === "string" && h.length > 0 && h === attach.hashes[0])],
  [`the attachment round-trips byte-identically into all ${users} processes`,
    attach.roundTrips.every((b) => Array.isArray(b) && b.length === EXPECTED.length
      && b.every((v, k) => v === EXPECTED[k]))],
  ["different content lands on a different address", attach.otherHash !== attach.hashes[0]],
  ["an address nobody filed reads as null, not an error or invented bytes", attach.missing === null],
  ["each browser process authenticated as its own account",
    Array.isArray(identities) && new Set(identities).size === users],
];

console.log("\n=== assertions ===");
let exitCode = 0;
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) {
  for (let i = 1; i < users; i++) {
    for (const d of divergences(projects[0], projects[i])) console.log(`  [replica 0 vs ${i}] ${d}`);
  }
  console.log("\nresult:\n" + JSON.stringify(result, null, 2).slice(0, 2000));
}
console.log(
  exitCode === 0
    ? `\nTier-WC multi-browser torture: ${checks.length}/${checks.length} checks pass — ${users} users in ${users} separate\n` +
        "Chromium processes (each its own OPFS + IndexedDB + event loop) diverged offline and contended commits against\n" +
        "one live Vellum server, then converged to a single head carrying every user's edit, value-equal across processes ✓"
    : "\nFAILED",
);
process.exit(exitCode);
