/**
 * the browser-storage tier — the real-browser torture tier (ADR 0015 phase 2; design note `spa-offline-torture-test-harness.md`, build
 * order step 3). It scales the single-actor `run-live-loop.mjs` to **several actors over the real browser substrate** —
 * OPFS pending logs, IndexedDB snapshots, Web Workers, the Web Locks single-writer — all against one live Vellum server,
 * over the shared {@link ./harness.mjs} scaffolding. Four checks, each exercising something the Node the engine-soak tier harness
 * structurally cannot (it has no real stores, workers, or cross-tab storage). They are named rather than lettered,
 * because this file used to label them A/B/C/D while the JAVA harness has its own Tier A-D and this tier is itself
 * called browser-storage — three different things wearing the letter B, one of them inside the other:
 *
 *   **convergence** — multi-user. Two independent users in two isolated browser *contexts* (each its own OPFS +
 *      IndexedDB) diverge offline from a shared base, then contend their commits against the live server — the second
 *      user's first commit is stale, so it rebases (update → retry) and merges the first user's edit. Both converge to
 *      one server head carrying both edits. This is the live E2E's optimistic-commit loop run for real, concurrently.
 *   **cross-tab** — shared-store recovery. Two tabs (two pages of *one* context → shared OPFS + IndexedDB + Web Locks)
 *      over one workspace: tab 1 commits then closes; tab 2, a different page, opens the same workspace and its checkout
 *      **recovers the durable state tab 1 left in the shared stores** (not a fresh server fetch), then commits on top.
 *      Both edits reach the server head, and both tabs name the same writer lock — the browser-only single-writer
 *      identity that has no Java analog.
 *   **single-writer** — the simultaneous race. Two LIVE workers on one workspace at once: the second is refused
 *      with a typed `WorkspaceBusyError` naming the condition, the holder keeps working, and the refused tab
 *      opens once the holder releases. `cross-tab` hands the workspace over sequentially; this one contends.
 *   **branch-isolation** — two branches of one project, live at once. A workspace is a (project, branch) pair,
 *      so two branches must get their own snapshot slot, pending log, and writer lock. When they do not, nothing raises: `checkout` recovers the
 *      existing snapshot, so the second branch adopts the first's state and reports the branch you asked for while
 *      holding the other's work. This check found exactly that — the worker entry keyed all three by project id — plus
 *      two upstream defects it was blocked by: the browser endpoint had no `history` at all, and the host's capability
 *      guard demanded `history` for every branching verb, so *no* browser branch verb worked against a real server.
 *
 *   The other three checks hold one branch each, which is why none of them could see it.
 *
 *   node vellum-client-web/e2e/run-browser-storage.mjs
 *
 * Prerequisites are the live harness's (skips, not fails, if absent): a JDK, the server dist, the transpiled bundle, and
 * Playwright's Chromium.
 */
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { runHarness } from "./harness.mjs";
import { DRIVEN_FAMILIES, divergences, familiesIn, normalise as normFull, wellFormed } from "./model-oracle.mjs";
import { assertDeclaredCount } from "../declared-count.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));

// The base carries enough structure for every operation family, not just attributes: `author` is a reference
// target, and `lib` holds a multi-reference and a feature map. Every check but `convergence` only touches `book`, so the
// extra elements are inert for them.
const el = (id, type, extra = {}) => ({
  id, type, attributes: {}, references: {}, maps: {}, featureMaps: {}, multiAttributes: {}, ...extra,
});
const BASE = {
  elements: [
    el("book", "Book", { attributes: { title: { k: "s", v: "orig" }, pages: { k: "i", v: 0 } } }),
    el("author", "Author", { attributes: { name: { k: "s", v: "ada" } } }),
    el("lib", "Library"),
  ],
};

// Operation constructors, one per family. The wire shapes are taken from the merge-parity corpus rather than
// written from memory — that corpus is what proves the transpiled engine and the Java Merger agree byte for
// byte, so it is the authority on what WireCodec accepts.
const attrOp = (feature, k, v, oldV) => ({ op: "attribute", element: "book", feature, oldValue: { k, v: oldV }, newValue: { k, v } });
const singleRefOp = (feature, to, from = null) =>
  ({ op: "singleRef", element: "book", feature, bidirectional: false, opposite: null, oldValue: from, newValue: to });
const multiAttrOp = (feature, values) =>
  ({ op: "multiAttr", element: "book", feature, isAdd: true, index: 0, values, unique: true });
const multiRefOp = (feature, values) =>
  ({ op: "multiRef", element: "lib", feature, bidirectional: false, opposite: null, isAdd: true, index: 0, values, unique: true });
const featureMapOp = (feature, entryFeature, ref) =>
  ({ op: "featureMap", element: "lib", feature, isAdd: true, index: 0, entryFeature, entryValue: { ref } });
const createOp = (id, type) => ({ op: "createDelete", isDelete: false, elements: [el(id, type)] });
// The five families the browser tiers never drove. Wire shapes taken from WireCodec.encodeOp, same as the six
// above — `map` writes a keyed map entry, the three `move*` ops reposition a value inside an INDEXED feature
// (so each needs two values present first, which is why the adds below carry two), and `composite` is a wrapper
// whose own round-trip is the thing under test.
const mapOp = (feature, key, value) =>
  ({ op: "map", element: "book", feature, key: { k: "s", v: key }, oldValue: null, newValue: { dat: { k: "s", v: value } } });
// The same family with an ELEMENT for its key. Not a variant for completeness' sake: a map key is encoded by
// `WireCodec.encodeValue`, so an element key is a tagged VALUE — `{k:"ref", v:"<id>"}` — where a reference-valued
// map ENTRY is a `MapValue`, `{ref:"<id>"}`. Two edge kinds, two shapes, and reading them the same way is what
// left the engine-soak tier's referential-integrity oracle unable to detect a dangling map key for its whole life. Every
// `map` op these tiers drove used a string key, so that shape had never crossed the browser boundary.
const mapOpKeyedByElement = (feature, keyTarget, value) =>
  ({ op: "map", element: "book", feature, key: { k: "ref", v: keyTarget }, oldValue: null, newValue: { dat: { k: "s", v: value } } });
const moveAttrOp = (feature, k, v, oldIndex, newIndex) =>
  ({ op: "moveAttr", element: "book", feature, value: { k, v }, oldIndex, newIndex });
const moveRefOp = (feature, value, oldIndex, newIndex) =>
  ({ op: "moveRef", element: "lib", feature, value, oldIndex, newIndex });
const moveFeatureMapOp = (feature, entryFeature, ref, oldIndex, newIndex) =>
  ({ op: "moveFeatureMap", element: "lib", feature, entryFeature, entryValue: { ref }, oldIndex, newIndex });
const compositeOp = (label, subOperations, representative = "book") =>
  ({ op: "composite", representative, label, subOperations });

/**
 * One edit touching eleven of the engine's twelve operation families (all but `reparent`), tagged so two scenarios can use it without colliding. The
 * `cross-tab` and `branch-isolation` checks use this for the same reason `convergence` does: the browser substrate — the OPFS pending log, the IndexedDB
 * snapshot slot, the worker boundary — is the part these tiers exist to exercise, and it had only ever carried
 * `attribute` ops. Anything family-sensitive in serialising, parking or recovering a change package was invisible.
 */
const mixedFamilyEdit = (tag) => [
  attrOp("title", "s", `${tag}-title`, "orig"),
  singleRefOp("writtenBy", "author"),
  // Two values, because the move below needs something to move. An indexed feature with one entry cannot
  // express a reordering at all, so a move op over it would be a no-op that still reports as driven.
  multiAttrOp("tags", [{ k: "s", v: `${tag}-tag` }, { k: "s", v: `${tag}-tag2` }]),
  createOp(`${tag}-note`, "Note"),
  multiRefOp("shelf", ["book", "author"]),
  featureMapOp("content", "borrowed", "author"),
  featureMapOp("content", "loaned", "book"),
  mapOp("index", `${tag}-key`, `${tag}-mapped`),
  mapOpKeyedByElement("byElement", "author", `${tag}-by-author`),
  moveAttrOp("tags", "s", `${tag}-tag`, 0, 1),
  moveRefOp("shelf", "book", 0, 1),
  moveFeatureMapOp("content", "loaned", "book", 0, 1),
  compositeOp(`${tag} grouped edit`, [attrOp("subtitle", "s", `${tag}-sub`, null)]),
];

// Gated soak (the design note's analog of `-Dvellum.torture=true`): out of the always-on fast path.
const SOAK = process.argv.includes("--soak");
const SOAK_USERS = Number(process.env.WB_SOAK_USERS ?? 4);
const SOAK_ROUNDS = Number(process.env.WB_SOAK_ROUNDS ?? 3);

const result = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: join(HERE, "browser-storage.browser.ts") }],
  async drive({ browser, origin, bundleNames }) {
    const workerCfg = (projectId, sessionId) => ({ bundleScripts: bundleNames, projectId, baseUrl: origin, sessionId, branch: "trunk" });
    // Drive one page's `window.wb.<method>(...args)` from Node.
    const on = (page) => (method, ...args) => page.evaluate(({ m, a }) => window.wb[m](...a), { m: method, a: args });
    const openPage = async (context) => {
      const page = await context.newPage();
      page.on("console", (m) => console.log("[page]", m.text()));
      page.on("pageerror", (e) => console.log("[pageerror]", e.message));
      await page.goto(origin + "/");
      return page;
    };

    // ---- Check "convergence": two independent users (two isolated contexts) converge over real stores --------------------------
    const ctxA1 = await browser.newContext();
    const ctxA2 = await browser.newContext();
    const p1 = await openPage(ctxA1);
    const p2 = await openPage(ctxA2);
    const wb1 = on(p1);
    const wb2 = on(p2);
    const PA = "wb-users";

    const s1 = await wb1("login", origin, "e2e", "e2epass");
    const s2 = await wb2("login", origin, "e2e", "e2epass");
    const baseVersion = await wb1("share", PA, "trunk", BASE);

    await wb1("open", "u1", { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PA, s1) });
    await wb2("open", "u2", { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PA, s2) });
    // Both check out the SAME base, then diverge offline on DIFFERENT attributes (no hard conflict).
    await wb1("checkout", "u1");
    await wb2("checkout", "u2");
    const u1Base = await wb1("baseVersion", "u1");
    const u2Base = await wb2("baseVersion", "u2");
    // A mixed-family package on each side, touching DISJOINT features so the merge is clean and every edit must
    // survive. Between them the two users exercise all six operation families — the browser tiers used to push
    // nothing but `attribute` through OPFS, the worker boundary and the live server, so five families had never
    // made that trip even though the parity corpus proves the engine encodes them all.
    await wb1("edit", "u1", [
      attrOp("title", "s", "u1-title", "orig"),                        // attribute
      singleRefOp("writtenBy", "author"),                               // singleRef
      multiAttrOp("tags", [{ k: "s", v: "u1-tag" }, { k: "s", v: "u1-tag2" }]), // multiAttr
      mapOp("index", "u1-key", "u1-mapped"),                            // map (string key)
      mapOpKeyedByElement("byElement", "author", "u1-by-author"),       // map (ELEMENT key)
      moveAttrOp("tags", "s", "u1-tag", 0, 1),                          // moveAttr
    ]);
    await wb2("edit", "u2", [
      attrOp("pages", "i", 42, 0),                        // attribute
      createOp("note", "Note"),                           // createDelete (create)
      multiRefOp("shelf", ["book", "author"]),            // multiRef
      featureMapOp("content", "borrowed", "author"),      // featureMap
      featureMapOp("content", "loaned", "book"),          // featureMap (a second, so a move has somewhere to go)
      moveRefOp("shelf", "book", 0, 1),                   // moveRef
      moveFeatureMapOp("content", "loaned", "book", 0, 1), // moveFeatureMap
      compositeOp("u2 grouped edit", [attrOp("subtitle", "s", "u2-sub", null)]), // composite
    ]);
    // Contend: u1 wins the race; u2's first commit is stale → it rebases (update merges u1's title) → retries.
    const u1Commit = await wb1("commitWithRebase", "u1", "u1 edits title");
    const u2Commit = await wb2("commitWithRebase", "u2", "u2 edits pages");
    // u1 pulls u2's now-committed change; everyone drains to one head.
    await wb1("drain", "u1");
    await wb2("drain", "u2");
    const u1Project = await wb1("project", "u1");
    const u2Project = await wb2("project", "u2");
    const u1Head = await wb1("baseVersion", "u1");
    const u2Head = await wb2("baseVersion", "u2");
    const headA = await (await fetch(origin + `/projects/${PA}/head?branch=trunk`, { headers: { "X-Session-Id": s1 } })).json();
    await ctxA1.close();
    await ctxA2.close();

    // ---- Check "cross-tab": two tabs of one context (shared OPFS + IndexedDB + Web Locks), one workspace ---------------------
    const ctxB = await browser.newContext();
    const tab1 = await openPage(ctxB);
    const wbT1 = on(tab1);
    const PB = "wb-tabs";
    const sb1 = await wbT1("login", origin, "e2e", "e2epass");
    await wbT1("share", PB, "trunk", BASE);
    await wbT1("open", "t1", { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PB, sb1) });
    await wbT1("checkout", "t1");
    await wbT1("edit", "t1", mixedFamilyEdit("tab1"));
    const t1Commit = await wbT1("commitWithRebase", "t1", "tab1 edits title");
    const t1Lock = await wbT1("lockName", PB);
    await wbT1("terminate", "t1"); // release the OPFS handle so the second tab can open the shared stores
    await tab1.close();

    const tab2 = await openPage(ctxB); // SAME context → shares OPFS + IndexedDB + Web Locks with tab1
    const wbT2 = on(tab2);
    const sb2 = await wbT2("login", origin, "e2e", "e2epass");
    await wbT2("open", "t2", { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PB, sb2) });
    await wbT2("checkout", "t2"); // local workspace already exists in the shared stores → RECOVER, don't re-fetch
    const t2Recovered = await wbT2("project", "t2"); // must carry tab1's committed title
    const t2BaseAfterRecover = await wbT2("baseVersion", "t2");
    await wbT2("edit", "t2", [attrOp("pages", "i", 99, 0)]);
    const t2Commit = await wbT2("commitWithRebase", "t2", "tab2 edits pages");
    const t2Lock = await wbT2("lockName", PB);
    const t2Project = await wbT2("project", "t2");
    const headB = await (await fetch(origin + `/projects/${PB}/head?branch=trunk`, { headers: { "X-Session-Id": sb2 } })).json();
    await ctxB.close();

    // ---- Check "single-writer": the SIMULTANEOUS multi-tab race — two LIVE workers on one workspace → single-writer typed error ----
    const ctxC = await browser.newContext();
    const PC = "wb-simul";
    const cp1 = await openPage(ctxC);
    const wbC1 = on(cp1);
    const sc1 = await wbC1("login", origin, "e2e", "e2epass");
    await wbC1("share", PC, "trunk", BASE);
    await wbC1("open", "c1", { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PC, sc1) });
    await wbC1("checkout", "c1"); // c1 now holds the OPFS sync-access handle, live (NOT terminated)

    // A second live tab of the same context opens the SAME workspace while c1 holds it → must fail with the typed
    // WorkspaceBusyError (single-writer), not an opaque OPFS DOMException.
    const cp2 = await openPage(ctxC);
    const wbC2 = on(cp2);
    const sc2 = await wbC2("login", origin, "e2e", "e2epass");
    const busy = await wbC2("openCatch", "c2", { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PC, sc2) });

    // c1 is unaffected by the contention: it keeps working.
    await wbC1("edit", "c1", [attrOp("title", "s", "c1-still-writing", "orig")]);
    const c1Commit = await wbC1("commitWithRebase", "c1", "c1 still writes after c2 was refused");
    await wbC1("terminate", "c1"); // release the handle
    await cp1.close();

    // Now that c1 released the handle, the second tab can open + recover the shared durable state.
    const afterRelease = await wbC2("openCatch", "c2b", { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PC, sc2) });
    let c2Recovered = null;
    if (afterRelease.ok) {
      await wbC2("checkout", "c2b");
      c2Recovered = await wbC2("project", "c2b");
    }
    await ctxC.close();

    // ---- Check "branch-isolation": two BRANCHES of one project, live at once in one context, over the real stores ------------------
    // The other three checks all hold one branch. This holds two, which is where the browser substrate stops
    // being incidental:
    // a project's OPFS pending log, its IndexedDB snapshot slot, and its Web Lock are all named from something, and
    // if that something is the project id then two branches silently share one workspace. The failure is not an
    // error -- the second branch's checkout *recovers* the first's durable state and reports the branch you asked
    // for while holding the other one's work. `branchSlot` exists for exactly this, and this is the only tier that
    // can prove it reaches the real stores.
    const ctxD = await browser.newContext();
    const PD = "wb-branches";
    const dp1 = await openPage(ctxD);
    const wbD1 = on(dp1);
    const sd1 = await wbD1("login", origin, "e2e", "e2epass");
    await wbD1("share", PD, "trunk", BASE);
    await wbD1("open", "dTrunk", { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PD, sd1) });
    await wbD1("checkout", "dTrunk");
    const dBranch = await wbD1("createBranch", "dTrunk", "feature");
    // Park uncommitted work on trunk. This is what a shared slot would leak into the other branch.
    await wbD1("edit", "dTrunk", mixedFamilyEdit("trunk-parked"));
    const dTrunkPendingBefore = await wbD1("pending", "dTrunk");

    // A second live worker on the SAME project but a DIFFERENT branch. Distinct workspace, so -- unlike the
    // `single-writer` check's
    // same-branch race -- this must be admitted, not refused as single-writer contention.
    const dp2 = await openPage(ctxD);
    const wbD2 = on(dp2);
    const sd2 = await wbD2("login", origin, "e2e", "e2epass");
    const dFeatureOpen = await wbD2("openCatch", "dFeature", {
      workerUrl: "/worker.bundle.js",
      workerCfg: { ...workerCfg(PD, sd2), branch: "feature" },
    });
    let dFeatureProject = null;
    let dFeaturePending = null;
    let dFeatureBase = null;
    let dFeatureCommit = null;
    if (dFeatureOpen.ok) {
      await wbD2("checkout", "dFeature");
      dFeatureProject = await wbD2("project", "dFeature"); // must be the branch base, NOT trunk's parked edit
      dFeaturePending = await wbD2("pending", "dFeature"); // must be empty; trunk's pending is trunk's
      dFeatureBase = await wbD2("baseVersion", "dFeature");
      await wbD2("edit", "dFeature", [attrOp("pages", "i", 7, 0)]);
      dFeatureCommit = await wbD2("commit", "dFeature", "feature edits pages");
    }
    // Trunk's parked work survived a whole branch lifecycle next to it.
    const dTrunkPendingAfter = await wbD1("pending", "dTrunk");
    const dTrunkProject = await wbD1("project", "dTrunk");
    const dSlots = [await wbD1("slotName", PD, "trunk"), await wbD1("slotName", PD, "feature")];
    const headDTrunk = await (await fetch(origin + `/projects/${PD}/head?branch=trunk`, { headers: { "X-Session-Id": sd1 } })).json();
    const headDFeature = await (await fetch(origin + `/projects/${PD}/head?branch=feature`, { headers: { "X-Session-Id": sd1 } })).json();
    await ctxD.close();

    // ---- Gated soak: N independent users (N isolated contexts) over R rounds converge over real stores -------------
    // Each user owns its own features of a shared element, so concurrent commits never hard-conflict; every round each
    // user makes a mixed-family edit offline then contends, first-wins-rest-rebase, against the live server. The
    // converged head must carry every user's whole accumulated history, and all N replicas must be value-equal.
    //
    // The soak's edit is mixed-family for a reason the one-shot checks cannot cover: this is the only path that
    // rebases the SAME user's package repeatedly. The additive families accumulate — after R rounds user i must hold
    // exactly R tags, R notes, R links and R feature-map entries — so a rebase that dropped, duplicated or reordered
    // an add shows up as an off-by-one in a count, not as a value that happens to look plausible. An attribute-only
    // soak cannot see any of that: last-write-wins on a scalar is idempotent under repetition, which is precisely the
    // property that makes it a weak oracle for repeated merges.
    let S = null;
    if (SOAK) {
      const users = SOAK_USERS;
      const rounds = SOAK_ROUNDS;
      const feats = Array.from({ length: users }, (_, i) => `a${i}`);
      // The move families need lists that already have two entries AT THE SHARED BASE, and they need their own
      // lists. Their own, because a move inside `tags${i}` / `links${i}` / `content${i}` would reorder exactly the
      // arrays whose round-order the accumulation assertions read, turning those oracles into statements about the
      // last move instead of about the rebase. Two entries at the base, because a move over a one-entry list is a
      // no-op that still reports as driven — the same trap the base checks hit.
      // One seeded pair PER ROUND, not one per user, and that is the second time this oracle had to be rewritten.
      // The first version gave each user a single pair and swapped it every round, reading the final order as a
      // parity check on how many swaps survived. It does not work, and the falsification said so: a move whose
      // `value` no longer sits at `oldIndex` is a no-op, so dropping round 2's move ALSO invalidates round 3's —
      // two swaps lost, parity restored, and the injected defect passed. **A count-parity oracle over operations
      // that invalidate each other is satisfied by the cascade it is supposed to detect.** Per-round lists make
      // each move independent: round r touches only `mv${i}r${r}`, nothing cascades, and a single dropped move
      // leaves exactly one list in seed order.
      const rounds1 = Array.from({ length: rounds }, (_, k) => k + 1);
      const seeded = (i) => ({
        multiAttributes: Object.fromEntries(rounds1.map((r) =>
          [`mv${i}r${r}`, [{ k: "s", v: `${i}-x` }, { k: "s", v: `${i}-y` }]])),
        references: Object.fromEntries(rounds1.map((r) => [`mvr${i}r${r}`, ["anchor", "anchor2"]])),
        featureMaps: Object.fromEntries(rounds1.map((r) => [`mvc${i}r${r}`, [
          { feature: "borrowed", value: { ref: "anchor" } },
          { feature: "borrowed", value: { ref: "anchor2" } },
        ]])),
      });
      const merged = (key) => Object.assign({}, ...Array.from({ length: users }, (_, i) => seeded(i)[key]));
      const soakBase = {
        elements: [
          el("n", "N", {
            attributes: Object.fromEntries([
              ...feats.map((f) => [f, { k: "i", v: 0 }]),
              ...Array.from({ length: users }, (_, i) => [`c${i}`, { k: "i", v: 0 }]), // the composite's own attribute
            ]),
            multiAttributes: merged("multiAttributes"),
            references: merged("references"),
            featureMaps: merged("featureMaps"),
          }),
          el("anchor", "Anchor"),   // singleRef alternates between these two, so every round is a real change
          el("anchor2", "Anchor"),
        ],
      };
      // Same wire shapes as the checks above, retargeted at the soak's element.
      const attrN = (feature, v, oldV) => ({ op: "attribute", element: "n", feature, oldValue: { k: "i", v: oldV }, newValue: { k: "i", v } });
      const sSingleRef = (feature, to, from) =>
        ({ op: "singleRef", element: "n", feature, bidirectional: false, opposite: null, oldValue: from, newValue: to });
      const sMultiAttr = (feature, v, index) =>
        ({ op: "multiAttr", element: "n", feature, isAdd: true, index, values: [{ k: "s", v }], unique: true });
      const sCreate = (id) => ({ op: "createDelete", isDelete: false, elements: [el(id, "Note")] });
      const sMultiRef = (feature, values, index) =>
        ({ op: "multiRef", element: "n", feature, bidirectional: false, opposite: null, isAdd: true, index, values, unique: true });
      const sFeatureMap = (feature, ref, index) =>
        ({ op: "featureMap", element: "n", feature, isAdd: true, index, entryFeature: "borrowed", entryValue: { ref } });
      const sMap = (feature, key, v) =>
        ({ op: "map", element: "n", feature, key: { k: "s", v: key }, oldValue: null, newValue: { dat: { k: "s", v } } });
      // An element-keyed put whose KEY is the element this same round's createDelete makes — so each package
      // carries a map entry keyed by something that does not exist until the package is applied, which is the
      // case a rebase is most likely to get wrong. It is also the only way to accumulate one element-keyed entry
      // per round: an element key must name a real element, and the round's own creation is the only fresh one.
      const sMapKeyed = (feature, keyTarget, v) =>
        ({ op: "map", element: "n", feature, key: { k: "ref", v: keyTarget }, oldValue: null, newValue: { dat: { k: "s", v } } });
      // Each round swaps its OWN seeded pair, 0 -> 1, so after the run every one of the R pairs must be reversed.
      // A move adds nothing, so it has no count to be off by; what stands in for the accumulating families'
      // exactly-R oracle is that all R of these independent reorderings survived the rebases.
      const sMoveAttr = (feature, v) => ({ op: "moveAttr", element: "n", feature, value: { k: "s", v }, oldIndex: 0, newIndex: 1 });
      const sMoveRef = (feature, value) => ({ op: "moveRef", element: "n", feature, value, oldIndex: 0, newIndex: 1 });
      const sMoveFeatureMap = (feature, ref) =>
        ({ op: "moveFeatureMap", element: "n", feature, entryFeature: "borrowed", entryValue: { ref }, oldIndex: 0, newIndex: 1 });
      const sComposite = (i, r, nv, prevC) => ({
        op: "composite", representative: "n", label: `soak-u${i}-r${r}`,
        subOperations: [
          { op: "attribute", element: "n", feature: `c${i}`, oldValue: { k: "i", v: prevC }, newValue: { k: "i", v: nv } },
          sMultiAttr(`ctags${i}`, `c${i}-r${r}`, r - 1),
        ],
      });
      /** The anchor user {@code i} points at in round {@code r} — alternating, so no round is a no-op re-set. */
      const anchorFor = (r) => (r % 2 === 1 ? "anchor" : "anchor2");
      /**
       * User {@code i}'s round-{@code r} package: every family, on user-private features, appending at the end of
       * each indexed list so the expected order after R rounds is round order.
       *
       * <p>The round's multiRef points at the element the round's own createDelete just made — so each package also
       * carries a reference to something that does not exist until that package is applied, which is the case a
       * rebase is most likely to get wrong.
       */
      const soakEdit = (i, r, nv, prevAttr) => [
        attrN(feats[i], nv, prevAttr),
        sSingleRef(`ref${i}`, anchorFor(r), r === 1 ? null : anchorFor(r - 1)),
        sMultiAttr(`tags${i}`, `u${i}-r${r}`, r - 1),
        sCreate(`note-${i}-${r}`),
        sMultiRef(`links${i}`, [`note-${i}-${r}`], r - 1),
        sFeatureMap(`content${i}`, anchorFor(r), r - 1),
        sMap(`m${i}`, `k-${r}`, `u${i}-r${r}`),
        sMapKeyed(`bye${i}`, `note-${i}-${r}`, `u${i}-r${r}`),
        sMoveAttr(`mv${i}r${r}`, `${i}-x`),
        sMoveRef(`mvr${i}r${r}`, "anchor"),
        sMoveFeatureMap(`mvc${i}r${r}`, "anchor"),
        // `c${i}` is seeded at 0 and set to the same `nv` as `a${i}` every round, so it shares `prevAttr` exactly.
        sComposite(i, r, nv, prevAttr),
      ];
      const PS = "wb-soak";
      const ctxs = [];
      const wbs = [];
      const sids = [];
      for (let i = 0; i < users; i++) {
        const c = await browser.newContext();
        const w = on(await openPage(c));
        ctxs.push(c);
        wbs.push(w);
        sids.push(await w("login", origin, "e2e", "e2epass"));
      }
      await wbs[0]("share", PS, "trunk", soakBase);
      for (let i = 0; i < users; i++) {
        await wbs[i]("open", `s${i}`, { workerUrl: "/worker.bundle.js", workerCfg: workerCfg(PS, sids[i]) });
        await wbs[i]("checkout", `s${i}`);
      }
      const prev = feats.map(() => 0);
      const pendingFamilies = [];
      for (let r = 1; r <= rounds; r++) {
        for (let i = 0; i < users; i++) {
          const nv = r * 100 + i + 1;
          await wbs[i]("edit", `s${i}`, soakEdit(i, r, nv, prev[i]));
          prev[i] = nv;
          // Sampled once: proof the package actually parked in OPFS is the broad one, so the counts below are a
          // statement about six families rather than about whatever the edit verb chose to keep.
          if (r === 1 && i === 0) pendingFamilies.push(...familiesIn(await wbs[i]("pending", `s${i}`)));
        }
        for (let i = 0; i < users; i++) await wbs[i]("commitWithRebase", `s${i}`, `round ${r} user ${i}`);
      }
      for (let i = 0; i < users; i++) await wbs[i]("drain", `s${i}`);
      const projects = [];
      const heads = [];
      for (let i = 0; i < users; i++) {
        projects.push(await wbs[i]("project", `s${i}`));
        heads.push(await wbs[i]("baseVersion", `s${i}`));
      }
      const serverHead = await (await fetch(origin + `/projects/${PS}/head?branch=trunk`, { headers: { "X-Session-Id": sids[0] } })).json();
      // Every accepted version, as the server materializes it, for the well-formedness clause below: an oracle that
      // reads only the converged head cannot see a version that was broken and repaired later (design ledger,
      // 2026-12-09, where the Java check of every version found what every end-state oracle had passed).
      const auth = { headers: { "X-Session-Id": sids[0] } };
      const history = (await (await fetch(origin + `/projects/${PS}/history?branch=trunk`, auth)).json()).versions ?? [];
      const versions = [];
      for (const v of history) {
        const at = await (await fetch(origin + `/projects/${PS}/checkoutVersion?version=${encodeURIComponent(v.id)}`, auth)).json();
        versions.push({ id: v.id, project: at.project });
      }
      for (const c of ctxs) await c.close();
      S = { users, rounds, feats, expected: prev, pendingFamilies, projects, heads, serverHead, versions };
    }

    return {
      convergence: { baseVersion, u1Base, u2Base, u1Commit, u2Commit, u1Project, u2Project, u1Head, u2Head, headA },
      crossTab: { t1Commit, t1Lock, t2Recovered, t2BaseAfterRecover, t2Commit, t2Lock, t2Project, headB },
      singleWriter: { busy, c1Commit, afterRelease, c2Recovered },
      branchIsolation: {
        dBranch, dTrunkPendingBefore, dFeatureOpen, dFeatureProject, dFeaturePending, dFeatureBase,
        dFeatureCommit, dTrunkPendingAfter, dTrunkProject, dSlots, headDTrunk, headDFeature,
      },
      S,
    };
  },
});

// ---- assertions ----------------------------------------------------------------------------------------------------
const { convergence, crossTab, singleWriter, branchIsolation, S } = result;
const byId = (p, id) => p?.elements?.find((e) => e.id === id);
const titleOf = (p) => byId(p, "book")?.attributes?.title?.v;
const pagesOf = (p) => byId(p, "book")?.attributes?.pages?.v;
const norm = (p) => JSON.stringify({ title: titleOf(p), pages: pagesOf(p) });

// Per-family readers for the `convergence` check. Positional access (elements[0]) would work today and break silently the first
// time an element is added ahead of `book`, which is exactly what widening the base just did.
/**
 * A single reference reads back as a **one-element list**, in the same `references` map that holds multi-valued
 * ones — `{ writtenBy: ["author"] }`, not `{ writtenBy: "author" }`. Worth pinning rather than smoothing over:
 * the first version of this check asserted the scalar form and failed while the merge was perfectly correct, and
 * the replica-equality oracle beside it passed throughout, which is what said the fault was in the reader.
 */
const refOf = (p, feature) => {
  const v = byId(p, "book")?.references?.[feature];
  return Array.isArray(v) ? v : v === undefined ? [] : [v];
};
const tagsOf = (p) => (byId(p, "book")?.multiAttributes?.tags ?? []).map((x) => x?.v ?? x);
const shelfOf = (p) => byId(p, "lib")?.references?.shelf ?? [];
const contentOf = (p) => byId(p, "lib")?.featureMaps?.content ?? [];
const mapOf = (p, feature) => byId(p, "book")?.maps?.[feature] ?? [];
// Read an ELEMENT-keyed entry by its key, using the key's real wire shape. `{k:"ref", v:"<id>"}` — not
// `{ref:"<id>"}`, which is what a reference-valued map ENTRY looks like. Writing this helper the wrong way would
// make every assertion below pass vacuously on `undefined === undefined`, which is exactly how the equivalent
// check in the engine-soak tier spent its whole life unable to fire.
const mapEntryKeyedBy = (p, feature, keyTarget) =>
  mapOf(p, feature).find((e) => e?.key?.k === "ref" && e?.key?.v === keyTarget) ?? null;
const subtitleOf = (p) => byId(p, "book")?.attributes?.subtitle?.v;

const checks = [
  // convergence — multi-user, over real, isolated browser stores.
  ["convergence: two users checked out the same shared base", convergence.u1Base === convergence.baseVersion && convergence.u2Base === convergence.baseVersion],
  ["convergence: user-1 committed (COMMITTED)", convergence.u1Commit?.status === "COMMITTED"],
  ["convergence: user-2 committed after rebasing onto user-1", convergence.u2Commit?.status === "COMMITTED" && convergence.u2Commit.version !== convergence.u1Commit?.version],
  ["convergence: both users converged to the same head", convergence.u1Head === convergence.u2Head && convergence.u1Head === convergence.headA?.version],
  ["convergence: converged head carries BOTH edits (u1 title + u2 pages)", titleOf(convergence.u1Project) === "u1-title" && pagesOf(convergence.u1Project) === 42],
  ["convergence: singleRef survived the merge (book.writtenBy -> author)", refOf(convergence.u1Project, "writtenBy").includes("author")],
  ["convergence: a single reference reads back as a one-element list, not a scalar", refOf(convergence.u1Project, "writtenBy").length === 1],
  ["convergence: multiAttr survived the merge (book.tags carries u1-tag)", tagsOf(convergence.u1Project).includes("u1-tag")],
  ["convergence: createDelete survived the merge (element 'note' exists)", byId(convergence.u1Project, "note") !== undefined],
  ["convergence: multiRef survived the merge (lib.shelf -> book)", JSON.stringify(shelfOf(convergence.u1Project)).includes("book")],
  ["convergence: featureMap survived the merge (lib.content has two entries)", contentOf(convergence.u1Project).length === 2],
  // The five families across the CONVERGENCE check, not just the recovery ones: these had never been part of a
  // two-user divergence in a browser at all, so nothing had ever asked whether they survive a rebase.
  ["convergence: map survived the merge and the rebase (book.maps.index)", mapOf(convergence.u1Project, "index").length === 1],
  ["convergence: an ELEMENT-keyed map entry survived the merge, key shape intact ({k:\"ref\"}, not {ref})",
    mapEntryKeyedBy(convergence.u1Project, "byElement", "author")?.value?.dat?.v === "u1-by-author"
      && mapEntryKeyedBy(convergence.u2Project, "byElement", "author")?.value?.dat?.v === "u1-by-author"],
  ["convergence: composite survived the merge (its sub-operation's effect is in the converged head)",
    subtitleOf(convergence.u1Project) === "u2-sub"],
  ["convergence: the three move families' orderings survived the merge, on both replicas",
    tagsOf(convergence.u1Project)[0] === "u1-tag2"
      && shelfOf(convergence.u1Project)[0] === "author"
      && contentOf(convergence.u1Project)[0]?.feature === "borrowed"
      && JSON.stringify(tagsOf(convergence.u2Project)) === JSON.stringify(tagsOf(convergence.u1Project))],
  ["convergence: both replicas equal at the converged head, across every family", normFull(convergence.u1Project) === normFull(convergence.u2Project)],
  // cross-tab — shared-store recovery + single-writer lock identity.
  ["cross-tab: tab-1 committed to the live server", crossTab.t1Commit?.status === "COMMITTED"],
  ["cross-tab: tab-2 checkout RECOVERED tab-1's durable state from the shared stores (title=tab1)", titleOf(crossTab.t2Recovered) === "tab1-title"],
  ["cross-tab: the recovered state carries every family, not just the attribute",
    refOf(crossTab.t2Recovered, "writtenBy").includes("author")
      && tagsOf(crossTab.t2Recovered).includes("tab1-tag")
      && byId(crossTab.t2Recovered, "tab1-note") !== undefined
      && JSON.stringify(shelfOf(crossTab.t2Recovered)).includes("book")
      && contentOf(crossTab.t2Recovered).length === 2],
  // The five families that had never crossed the browser boundary in any form. Asserted by their EFFECT on the
  // recovered state rather than by their presence in the log, because a family that serialises and replays into
  // the wrong place is exactly what an op-count check cannot see.
  ["cross-tab: the recovered state carries `map` (an op family no browser scenario had ever driven)",
    mapOf(crossTab.t2Recovered, "index").length === 1],
  ["cross-tab: an ELEMENT-keyed map entry survived OPFS + IndexedDB recovery with its key still a ref",
    mapEntryKeyedBy(crossTab.t2Recovered, "byElement", "author")?.value?.dat?.v === "tab1-by-author"],
  ["cross-tab: the recovered state carries `composite` (its sub-operation's effect survived the wrapper)",
    subtitleOf(crossTab.t2Recovered) === "tab1-sub"],
  ["cross-tab: the three move families reordered INDEXED features, and the order survived recovery",
    tagsOf(crossTab.t2Recovered)[0] === "tab1-tag2"
      && shelfOf(crossTab.t2Recovered)[0] === "author"
      && contentOf(crossTab.t2Recovered)[0]?.feature === "borrowed"],
  ["cross-tab: recovered base == tab-1's committed head", crossTab.t2BaseAfterRecover === crossTab.t1Commit?.version],
  ["cross-tab: tab-2 committed on top (COMMITTED)", crossTab.t2Commit?.status === "COMMITTED" && crossTab.t2Commit.version !== crossTab.t1Commit?.version],
  ["cross-tab: both tabs' edits reached the server head", titleOf(crossTab.t2Project) === "tab1-title" && pagesOf(crossTab.t2Project) === 99 && crossTab.headB?.version === crossTab.t2Commit?.version],
  ["cross-tab: both tabs name the same writer lock (vellum:writer:wb-tabs)", crossTab.t1Lock === crossTab.t2Lock && crossTab.t1Lock === "vellum:writer:wb-tabs"],
  // single-writer — simultaneous two-live-worker race, enforced with a typed, actionable error.
  ["single-writer: a 2nd live worker on one workspace is refused with the typed WorkspaceBusyError", singleWriter.busy?.ok === false && singleWriter.busy.name === "WorkspaceBusyError"],
  ["single-writer: the refusal names the single-writer condition (already open in another tab)", /already open in another tab/i.test(singleWriter.busy?.message ?? "")],
  ["single-writer: the holding tab keeps working while the 2nd is refused", singleWriter.c1Commit?.status === "COMMITTED"],
  ["single-writer: after the holder releases, the 2nd tab opens and recovers the shared state", singleWriter.afterRelease?.ok === true && titleOf(singleWriter.c2Recovered) === "c1-still-writing"],
  // branch-isolation — two branches of one project are two workspaces, over the real browser stores.
  ["branch-isolation: the branch was created off the trunk head", branchIsolation.dBranch?.name === "feature"],
  // `branchSlot` alone, which is a pure function and was never the broken part -- it is pinned here for the migration
  // property (the default branch keeps the bare project id, so existing stored workspaces do not move). That the
  // *worker* actually routes through it is what the behavioural checks below prove; this one would pass either way.
  ["branch-isolation: branchSlot separates branches and leaves the default one on the bare project id", branchIsolation.dSlots?.[0] !== branchIsolation.dSlots?.[1] && branchIsolation.dSlots?.[0] === "wb-branches"],
  ["branch-isolation: a 2nd live worker on a DIFFERENT branch is admitted, not refused as single-writer", branchIsolation.dFeatureOpen?.ok === true],
  ["branch-isolation: the feature checkout did NOT adopt trunk's parked edit", titleOf(branchIsolation.dFeatureProject) === "orig"],
  ["branch-isolation: the feature workspace has its own (empty) pending log", Array.isArray(branchIsolation.dFeaturePending) && branchIsolation.dFeaturePending.length === 0],
  ["branch-isolation: the feature workspace is based on the branch head", branchIsolation.dFeatureBase === branchIsolation.dBranch?.head],
  ["branch-isolation: the feature commit landed (COMMITTED)", branchIsolation.dFeatureCommit?.status === "COMMITTED"],
  ["branch-isolation: the commit advanced ONLY the feature head", branchIsolation.headDFeature?.version === branchIsolation.dFeatureCommit?.version && branchIsolation.headDTrunk?.version === branchIsolation.dBranch?.head],
  ["branch-isolation: trunk's parked work survived the branch's whole lifecycle", JSON.stringify(branchIsolation.dTrunkPendingAfter) === JSON.stringify(branchIsolation.dTrunkPendingBefore) && titleOf(branchIsolation.dTrunkProject) === "trunk-parked-title"],
  // The equality above is only worth something if the log it compares is actually broad: two empty logs are also
  // equal. This is that anti-vacuity floor, and it is the specific claim the browser tiers could not make before —
  // an UNCOMMITTED change package of every family, serialised into OPFS, surviving another workspace's entire
  // lifecycle beside it, and read back unchanged.
  ["branch-isolation: the parked log spans eleven of the engine's twelve operation families, so its survival means something",
    JSON.stringify(familiesIn(branchIsolation.dTrunkPendingBefore)) === JSON.stringify(DRIVEN_FAMILIES)],
  ["branch-isolation: the feature branch adopted none of trunk's parked families, not just none of its title",
    refOf(branchIsolation.dFeatureProject, "writtenBy").length === 0
      && tagsOf(branchIsolation.dFeatureProject).length === 0
      && byId(branchIsolation.dFeatureProject, "trunk-parked-note") === undefined
      && contentOf(branchIsolation.dFeatureProject).length === 0
      && mapOf(branchIsolation.dFeatureProject, "index").length === 0
      && mapOf(branchIsolation.dFeatureProject, "byElement").length === 0
      && subtitleOf(branchIsolation.dFeatureProject) === undefined],
];

// Gated soak assertions (only when --soak): N users × R rounds must all converge to one head carrying every user's
// latest value, with all N real-browser replicas value-equal.
if (S) {
  const head = S.projects[0];
  // By id, not `elements[0]`: the soak base grew reference anchors, and a positional read would have gone on
  // "passing" against whichever element happened to sort first. This is the same trap the `convergence` readers hit.
  const n = (p) => byId(p, "n");
  const attrs = (p) => n(p)?.attributes ?? {};
  const listOf = (p, kind, feature) => n(p)?.[kind]?.[feature] ?? [];
  const R = S.rounds;
  const lastAnchor = R % 2 === 1 ? "anchor" : "anchor2";

  const allAtHead = S.heads.every((h) => h === S.serverHead?.version);
  const headCarriesAll = S.feats.every((f, i) => attrs(head)[f]?.v === S.expected[i]);
  const allEqual = S.projects.every((p) => normFull(p) === normFull(head));
  const users = Array.from({ length: S.users }, (_, i) => i);

  // Last-write-wins families: the surviving value must be the LAST round's, not merely one of them.
  const refsSettled = users.every((i) => JSON.stringify(listOf(head, "references", `ref${i}`)) === JSON.stringify([lastAnchor]));
  // Additive families: exactly R, in round order. A dropped rebase undercounts; a replayed one overcounts.
  const tagsAccumulated = users.every((i) =>
    JSON.stringify(listOf(head, "multiAttributes", `tags${i}`).map((x) => x?.v ?? x))
      === JSON.stringify(Array.from({ length: R }, (_, r) => `u${i}-r${r + 1}`)));
  const notesAccumulated = users.every((i) =>
    Array.from({ length: R }, (_, r) => `note-${i}-${r + 1}`).every((id) => byId(head, id) !== undefined));
  const linksAccumulated = users.every((i) =>
    JSON.stringify(listOf(head, "references", `links${i}`))
      === JSON.stringify(Array.from({ length: R }, (_, r) => `note-${i}-${r + 1}`)));
  const mapsAccumulated = users.every((i) => listOf(head, "featureMaps", `content${i}`).length === R);
  // The keyed map is additive too — a fresh key per round — so it gets the same exactly-R oracle as the lists.
  const keyedMapAccumulated = users.every((i) =>
    JSON.stringify(listOf(head, "maps", `m${i}`).map((e) => e?.key?.v))
      === JSON.stringify(Array.from({ length: R }, (_, r) => `k-${r + 1}`)));
  // The element-keyed map accumulates the same way, and its oracle reads BOTH halves of the key: the tag must
  // still be `ref` (a key that decayed into a string would otherwise pass on its `v` alone) and the id must name
  // the element that round created.
  const elementKeyedMapAccumulated = users.every((i) =>
    JSON.stringify(listOf(head, "maps", `bye${i}`).map((e) => `${e?.key?.k}:${e?.key?.v}`))
      === JSON.stringify(Array.from({ length: R }, (_, r) => `ref:note-${i}-${r + 1}`)));
  // The move families add nothing, so there is no count to be off by. Each round reorders its OWN seeded pair, so
  // the standing-in oracle is that all R independent reorderings survived: every pair must end up reversed, and a
  // single dropped move leaves exactly one pair in seed order and names it.
  const rs = Array.from({ length: R }, (_, k) => k + 1);
  const movesSettled = users.every((i) => rs.every((r) =>
    JSON.stringify(listOf(head, "multiAttributes", `mv${i}r${r}`).map((x) => x?.v ?? x)) === JSON.stringify([`${i}-y`, `${i}-x`])
    && JSON.stringify(listOf(head, "references", `mvr${i}r${r}`)) === JSON.stringify(["anchor2", "anchor"])
    && JSON.stringify(listOf(head, "featureMaps", `mvc${i}r${r}`).map((e) => e?.value?.ref)) === JSON.stringify(["anchor2", "anchor"])));
  // The composite is read by its EFFECT on both sub-operations: the wrapper could survive a rebase while losing
  // half of what it wrapped, and a check on either half alone would not see that.
  const compositesLanded = users.every((i) =>
    attrs(head)[`c${i}`]?.v === S.expected[i]
    && JSON.stringify(listOf(head, "multiAttributes", `ctags${i}`).map((x) => x?.v ?? x))
      === JSON.stringify(Array.from({ length: R }, (_, r) => `c${i}-r${r + 1}`)));

  // Referential integrity, unique references and map keys, and the users' single references (`ref0`…), at every
  // accepted version. No feature-map member is held once here: `borrowed` names an anchor every round, alternating, so
  // it repeats by design — its operations carry no `unique`, and the accumulation clause counts exactly R entries.
  const singleValuedFeatures = new Set(Array.from({ length: S.users }, (_, i) => `ref${i}`));
  const firstIllFormed = S.versions
    .map((v) => {
      const problem = wellFormed(v.project, { singleValuedFeatures });
      return problem && `${v.id}: ${problem}`;
    })
    .find((p) => p) ?? null;
  checks.push(
    [`SOAK: all ${S.users} users drained to the server head (${S.rounds} rounds)`, allAtHead],
    ["SOAK: converged head carries every user's latest value", headCarriesAll],
    [`SOAK: all ${S.users} real-browser replicas are value-equal, across every family`, allEqual],
    // Anti-vacuity: the counts below only mean something if the package that was parked and rebased was broad.
    ["SOAK: the parked round-1 package spanned ALL ELEVEN families these tiers drive",
      JSON.stringify(S.pendingFamilies) === JSON.stringify(DRIVEN_FAMILIES)],
    [`SOAK: singleRef settled on the LAST round's target for every user (${lastAnchor})`, refsSettled],
    [`SOAK: multiAttr accumulated exactly ${R} tags per user, in round order`, tagsAccumulated],
    [`SOAK: createDelete accumulated all ${R} created elements per user`, notesAccumulated],
    [`SOAK: multiRef accumulated exactly ${R} links per user, in round order`, linksAccumulated],
    [`SOAK: featureMap accumulated exactly ${R} entries per user`, mapsAccumulated],
    [`SOAK: map accumulated exactly ${R} keyed entries per user, in round order`, keyedMapAccumulated],
    [`SOAK: the ELEMENT-keyed map accumulated ${R} entries per user, each keyed by that round's created element`,
      elementKeyedMapAccumulated],
    [`SOAK: the three move families reversed all ${R} of each user's per-round seeded pairs`, movesSettled],
    [`SOAK: composite landed BOTH sub-operations every round (attribute + ${R} accumulated tags)`, compositesLanded],
    [`SOAK: every one of the ${S.versions.length} accepted versions is well formed${firstIllFormed ? ` — ${firstIllFormed}` : ""}`,
      S.versions.length > S.rounds && !firstIllFormed],
  );
}

console.log("\n=== assertions ===");
let exitCode = 0;
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}

/**
 * Anti-vacuity floor. This tier reports `${checks.length}/${checks.length}`, so a list that got shorter still
 * prints a green — and the two ways it can get shorter are both silent. A truncated build or an early return
 * drops clauses; and `--soak` failing to take effect drops the fourteen SOAK clauses while the run still says
 * "56/56"-shaped success at 42. Neither is hypothetical now that this runs unattended in CI: nobody reads the
 * count.
 *
 * <p>Both numbers moved when the tiers widened from six operation families to eleven, and the floor had gone
 * STALE rather than wrong: base grew 34 -> 40 -> 42 and soak 43 -> 52 -> 55 (56 since the every-version clause), so the original `43` was satisfied
 * by a soak run missing nine of its clauses. A floor that is not moved with the suite degrades into a floor under nothing.
 *
 * A floor rather than an exact match, so adding checks never breaks the guard — removing them has to be
 * deliberate enough to edit this line.
 *
 * The floor is keyed on the **command line**, deliberately not on `SOAK`. Writing `SOAK ? 55 : 42` was the first
 * attempt and it is worthless against the defect it exists for: forcing `SOAK` false drops the fourteen clauses
 * *and* lowers the floor to 42, so the run passes. A guard that reads the same flag the defect corrupts cannot see that
 * defect. Read the request, and compare it against what actually ran.
 */
const MINIMUM = process.argv.includes("--soak") ? 56 : 42;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} checks ran, expected at least ${MINIMUM}`
    + (SOAK ? " for a --soak run (the 14 SOAK clauses may not have been added)" : ""));
  exitCode = 1;
}
if (exitCode !== 0) {
  // Name what differs, not just that something does: on a replica-equality failure the interesting distinction is
  // a genuine divergence versus the same value in a different representation, and that is the one "not equal" hides.
  for (const [label, a, b] of [["convergence: u1 vs u2", convergence.u1Project, convergence.u2Project],
    ...(S ? S.projects.slice(1).map((p, i) => [`SOAK: replica 0 vs ${i + 1}`, S.projects[0], p]) : [])]) {
    for (const d of divergences(a, b)) console.log(`  [${label}] ${d}`);
  }
  console.log("\nresult:\n" + JSON.stringify(result, null, 2).slice(0, 2600));
}
console.log(
  exitCode === 0
    ? `\nbrowser-storage torture: ${checks.length}/${checks.length} checks pass — the transpiled offline loop ran at\n` +
        "multi-actor scale over REAL browser storage: two isolated-context users diverged and contended commits against a\n" +
        "live Vellum server and converged to one head carrying both edits; two tabs of one context handed a shared\n" +
        "workspace across OPFS + IndexedDB (recover, no clobber) under one Web-Lock writer identity; and a simultaneous\n" +
        "second live worker on one workspace was refused with the typed single-writer WorkspaceBusyError, then admitted\n" +
        "once the holder released; and two BRANCHES of one project ran side by side as separate workspaces -- own slot,\n" +
        "own pending log, own writer lock -- neither adopting the other's state ✓" +
        (S ? `\n(+ soak: ${S.users} users × ${S.rounds} rounds all converged over real stores)` : "")
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
