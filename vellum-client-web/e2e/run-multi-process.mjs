/**
 * the multi-process tier — the multi-browser torture tier (ADR 0015 phase 2; design note `spa-offline-torture-test-harness.md`, build
 * order step 4: "multi-browser vs one live server, the true multi-user soak"). Where the browser-storage tier runs N users as isolated
 * *contexts* inside one Chromium (shared browser process + event loop, partitioned storage), the multi-process tier runs each user in a
 * **separate Chromium process** — its own OPFS/IndexedDB, its own event loop, sharing nothing with the others but the
 * live Vellum server. This is the closest the harness gets to real independent clients: genuine OS-level concurrency and
 * process isolation, so a crash or a storage quirk in one browser cannot touch another's.
 *
 * The oracle is the browser-storage tier check A's, scaled across processes: N users check out a shared base, diverge offline, contend
 * their commits against the live server (first-wins, rest rebase), then drain. The converged head must carry every
 * user's edit and all N replicas — in N different browser processes — must be value-equal.
 *
 * <p>Beyond convergence it covers the cross-cutting state the model oracle cannot see: **attachments** (bytes in a
 * content-addressed store beside the model) and **presence** (live connection state). Presence is the one this tier
 * is uniquely placed to test — each peer is a different account holding its own WebSocket in its own OS process, so
 * a peer leaving can be staged as a real process death rather than a polite close.
 *
 * <p>Each user's divergence spans **eleven of the engine's twelve operation families** (all but `reparent`, which these scenarios do not drive) — attribute,
 * singleRef, multiRef, multiAttr, featureMap, createDelete, map, the three move families, and composite — not
 * just an attribute. The narrower version of this scenario passed for months while
 * exercising one family in six through the browser stack: cross-process convergence was proven for scalar attribute
 * writes and merely assumed for everything a real editor does. Each family's clause was falsified by dropping its
 * operation and confirming this check, and only this check, goes red.
 *
 *   node vellum-client-web/e2e/run-multi-process.mjs            # 2 browsers (fast)
 *   node vellum-client-web/e2e/run-multi-process.mjs --soak     # WC_USERS browsers (default 3), gated heavier soak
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
import { assertDeclaredCount } from "../declared-count.mjs";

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
  { op: "multiRef", element: "doc", feature: `links${i}`, bidirectional: false, opposite: null, isAdd: true, index: 0, values: ["anchor", "doc"], unique: true },
  { op: "featureMap", element: "doc", feature: `content${i}`, isAdd: true, index: 0, entryFeature: "borrowed", entryValue: { ref: "anchor" } },
  { op: "featureMap", element: "doc", feature: `content${i}`, isAdd: true, index: 0, entryFeature: "loaned", entryValue: { ref: "doc" } },
  // The five families no browser scenario drove until now. Each stays on this process's OWN feature, the same
  // discipline the six above follow — a shared indexed feature reordered by two processes at once is a genuine
  // ordering conflict, and this scenario is about whether the families survive the trip, not about resolving one.
  { op: "map", element: "doc", feature: `m${i}`, key: { k: "s", v: `u${i}-key` }, oldValue: null, newValue: { dat: { k: "s", v: `u${i}-mapped` } } },
  // The same family keyed by an ELEMENT rather than a string, keyed by the element this package itself creates.
  // A map key is encoded by WireCodec.encodeValue, so it travels as a tagged value — {k:"ref", v:"<id>"} — and
  // not as the {ref:"<id>"} a reference-valued map ENTRY carries. Every `map` op these tiers drove used a string
  // key, so the shape that distinguishes the two had never crossed a browser process boundary.
  { op: "map", element: "doc", feature: `bye${i}`, key: { k: "ref", v: `note${i}` }, oldValue: null, newValue: { dat: { k: "s", v: `u${i}-by-note` } } },
  { op: "multiAttr", element: "doc", feature: `own${i}`, isAdd: true, index: 0, values: [{ k: "s", v: "first" }, { k: "s", v: "second" }], unique: true },
  { op: "moveAttr", element: "doc", feature: `own${i}`, value: { k: "s", v: "first" }, oldIndex: 0, newIndex: 1 },
  { op: "moveRef", element: "doc", feature: `links${i}`, value: "anchor", oldIndex: 0, newIndex: 1 },
  { op: "moveFeatureMap", element: "doc", feature: `content${i}`, entryFeature: "loaned", entryValue: { ref: "doc" }, oldIndex: 0, newIndex: 1 },
  { op: "composite", representative: "doc", label: `u${i} grouped`, subOperations: [attrN(`c${i}`, 7, 0)] },
];

/**
 * The same six families again, on the `feature` branch. Distinct features and values throughout, so a check can
 * tell a branch edit from a trunk one — which is what "the branch did not leak into trunk" needs to mean anything.
 * The attribute's `oldValue` is the *converged trunk value* (`i + 1`), because that head is the branch's base.
 */
const featureEdit = (i) => [
  attrN(`a${i}`, 100 + i, i + 1),
  { op: "singleRef", element: "doc", feature: `fref${i}`, bidirectional: false, opposite: null, oldValue: null, newValue: "anchor" },
  { op: "multiAttr", element: "doc", feature: "tags", isAdd: true, index: 0, values: [{ k: "s", v: `f${i}-tag` }], unique: true },
  { op: "createDelete", isDelete: false, elements: [el(`fnote${i}`, "Note")] },
  { op: "multiRef", element: "doc", feature: `flinks${i}`, bidirectional: false, opposite: null, isAdd: true, index: 0, values: ["anchor", "doc"], unique: true },
  { op: "featureMap", element: "doc", feature: `fcontent${i}`, isAdd: true, index: 0, entryFeature: "borrowed", entryValue: { ref: "anchor" } },
  { op: "featureMap", element: "doc", feature: `fcontent${i}`, isAdd: true, index: 0, entryFeature: "loaned", entryValue: { ref: "doc" } },
  { op: "map", element: "doc", feature: `fm${i}`, key: { k: "s", v: `f${i}-key` }, oldValue: null, newValue: { dat: { k: "s", v: `f${i}-mapped` } } },
  { op: "map", element: "doc", feature: `fbye${i}`, key: { k: "ref", v: `fnote${i}` }, oldValue: null, newValue: { dat: { k: "s", v: `f${i}-by-note` } } },
  { op: "multiAttr", element: "doc", feature: `fown${i}`, isAdd: true, index: 0, values: [{ k: "s", v: "first" }, { k: "s", v: "second" }], unique: true },
  { op: "moveAttr", element: "doc", feature: `fown${i}`, value: { k: "s", v: "first" }, oldIndex: 0, newIndex: 1 },
  { op: "moveRef", element: "doc", feature: `flinks${i}`, value: "anchor", oldIndex: 0, newIndex: 1 },
  { op: "moveFeatureMap", element: "doc", feature: `fcontent${i}`, entryFeature: "loaned", entryValue: { ref: "doc" }, oldIndex: 0, newIndex: 1 },
  { op: "composite", representative: "doc", label: `f${i} grouped`, subOperations: [attrN(`fc${i}`, 9, 0)] },
];

const result = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: join(HERE, "browser-storage.browser.ts") }], // reuse the browser-storage per-actor primitives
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

    // ---- convergence on a NON-DEFAULT branch ----------------------------------------------------------------------
    // Every convergence check in this project — the engine-soak tier's oracles, the browser-storage tier's soak, and everything above — runs on `trunk`. A
    // rebase path that quietly assumed the default branch would pass all of them. So the whole contention exercise
    // is run again on a branch: each process opens a *second* workspace on `feature`, diverges across all six
    // families, and contends against the live server.
    //
    // This is deliberately NOT a port of the browser-storage tier's check D. That one is about a project's OPFS slot, IndexedDB slot and
    // Web Lock all being named from the branch as well as the project, and it needs two branches inside ONE browser
    // to mean anything — here each process has its own storage, so there is nothing to collide. What multi-process adds is the
    // other half: branch isolation across genuinely concurrent clients on the *server*, and rebase-on-a-branch.
    const branch = {};
    branch.created = await wb[0]("createBranch", `u0`, "feature");
    for (let i = 0; i < USERS; i++) {
      await wb[i]("open", `f${i}`, { workerUrl: "/worker.bundle.js", workerCfg: { ...workerCfg(PC, sids[i]), branch: "feature" } });
      await wb[i]("checkout", `f${i}`);
    }
    // (That the two workspaces sit on different OPFS/IndexedDB/lock slots is the browser-storage tier's check D — it needs two branches
    // inside ONE browser to mean anything, and is a pure function of the names besides. Not repeated here.)
    branch.bases = [];
    for (let i = 0; i < USERS; i++) branch.bases.push(await wb[i]("baseVersion", `f${i}`));

    for (let i = 0; i < USERS; i++) await wb[i]("edit", `f${i}`, featureEdit(i));
    for (let i = 0; i < USERS; i++) await wb[i]("commitWithRebase", `f${i}`, `user ${i} on feature`);
    for (let i = 0; i < USERS; i++) await wb[i]("drain", `f${i}`);

    branch.projects = [];
    branch.heads = [];
    for (let i = 0; i < USERS; i++) {
      branch.projects.push(await wb[i]("project", `f${i}`));
      branch.heads.push(await wb[i]("baseVersion", `f${i}`));
    }
    const headOf = async (b) =>
      (await (await fetch(origin + `/projects/${PC}/head?branch=${b}`, { headers: { "X-Session-Id": sids[0] } })).json());
    branch.featureHead = await headOf("feature");
    branch.trunkHeadAfter = await headOf("trunk");
    // And the branch's commits must not have leaked back into each process's still-open TRUNK workspace.
    branch.trunkProjectsAfter = [];
    for (let i = 0; i < USERS; i++) branch.trunkProjectsAfter.push(await wb[i]("project", `u${i}`));

    // ---- presence across separate browser processes ---------------------------------------------------------------
    // The other cross-cutting state the convergence oracle cannot see, and the one this tier is uniquely placed to
    // test: presence is *live connection* state, so N sessions of one account in one process prove nothing about it.
    // Here each peer is a different account in a different OS process holding its own WebSocket.
    const presence = {};
    for (let i = 0; i < USERS; i++) await wb[i]("presenceOpen", PC);
    for (let i = 0; i < USERS; i++) await wb[i]("presenceAnnounce", `node-u${i}`);

    /** Polls every live process's peer view until `holds`, or gives up and returns the last views seen. */
    const views = async (holds, live = USERS, ms = 20000) => {
      const deadline = Date.now() + ms;
      for (;;) {
        const seen = [];
        for (let i = 0; i < live; i++) seen.push(await wb[i]("presencePeers"));
        if (holds(seen) || Date.now() > deadline) return seen;
        await new Promise((r) => setTimeout(r, 100));
      }
    };

    const named = (view) => view.map((p) => p.user).sort();
    const everyone = IDENTITIES.slice(0, USERS).map(([u]) => u).sort();
    presence.all = await views((seen) => seen.every((v) => named(v).join() === everyone.join()));

    // A graceful withdraw from the LAST process must remove exactly that peer from every other process's view.
    const leaver = IDENTITIES[USERS - 1][0];
    await wb[USERS - 1]("presenceAnnounce", `node-u${USERS - 1}`); // (already announced; re-announce is a heartbeat)
    await wb[USERS - 1]("presenceClose");
    presence.afterWithdraw = await views((seen) => seen.every((v) => !named(v).some((user) => user === leaver)), USERS - 1);
    presence.leaver = leaver;

    // And an ABRUPT departure — the browser process itself dying, not a polite close — must do the same. Only this
    // tier can stage that: killing a Chromium process takes its presence socket down with no withdraw frame, so the
    // peer is dropped only if the server reacts to the socket *closing* rather than to a message. The leaver rejoins
    // first (and is confirmed visible again, so the kill has something to remove and the check cannot pass vacuously
    // on a peer that was already gone), then its whole browser is closed.
    await wb[USERS - 1]("presenceOpen", PC);
    await wb[USERS - 1]("presenceAnnounce", `node-u${USERS - 1}`);
    presence.rejoined = await views((seen) => seen.every((v) => named(v).some((user) => user === leaver)), USERS - 1);
    await browsers[USERS - 1].close(); // never browsers[0]: that is the harness's own, and USERS >= 2
    presence.afterKill = await views((seen) => seen.every((v) => !named(v).some((user) => user === leaver)), USERS - 1);

    return { users: USERS, baseVersion, bases, projects, heads, serverHead, attach, branch, presence,
             identities: IDENTITIES.slice(0, USERS).map(([u]) => u) };
  },
});

// ---- assertions ----------------------------------------------------------------------------------------------------
const { users, baseVersion, bases, projects, heads, serverHead, attach, branch, presence, identities } = result;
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
/** An element-keyed map entry, read by the key's REAL wire shape: `{k:"ref", v:"<id>"}`, not `{ref:"<id>"}`.
 *  Both halves are checked, because a key that decayed into a plain string would still carry the right `v`. */
const keyedByElement = (p, feature, keyTarget) =>
  (byId(p, "doc")?.maps?.[feature] ?? []).find((e) => e?.key?.k === "ref" && e?.key?.v === keyTarget) ?? null;

/** Did user i's whole mixed-family package survive the merge? */
const userSurvived = (p, i) =>
  attrs(p)[`a${i}`]?.v === i + 1
  && asList(refs(p)[`ref${i}`]).includes("anchor")
  && (byId(p, "doc")?.multiAttributes?.tags ?? []).some((t) => (t?.v ?? t) === `u${i}-tag`)
  && byId(p, `note${i}`) !== undefined
  && asList(refs(p)[`links${i}`]).includes("anchor")
  && (byId(p, "doc")?.featureMaps?.[`content${i}`] ?? []).length === 2
  // The five families that had never crossed a browser boundary, asserted by their EFFECT: the map entry
  // exists, the composite's sub-operation landed, and each of the three indexed features carries the order the
  // move put it in. A move that serialised but replayed as a no-op would pass an op-count check and fail here.
  && (byId(p, "doc")?.maps?.[`m${i}`] ?? []).length === 1
  && attrs(p)[`c${i}`]?.v === 7
  && (byId(p, "doc")?.multiAttributes?.[`own${i}`] ?? []).map((x) => x?.v ?? x)[0] === "second"
  && asList(refs(p)[`links${i}`])[0] === "doc"
  && (byId(p, "doc")?.featureMaps?.[`content${i}`] ?? [])[0]?.feature === "borrowed"
  // The element-keyed map entry, keyed by the element this same package created — so it also proves a map key
  // naming something that did not exist at the base survived the rebase with its key still a ref.
  && keyedByElement(p, `bye${i}`, `note${i}`)?.value?.dat?.v === `u${i}-by-note`;

/** The same question on the `feature` branch: did user i's whole branch package survive the branch merge? */
const featureSurvived = (p, i) =>
  attrs(p)[`a${i}`]?.v === 100 + i
  && asList(refs(p)[`fref${i}`]).includes("anchor")
  && (byId(p, "doc")?.multiAttributes?.tags ?? []).some((t) => (t?.v ?? t) === `f${i}-tag`)
  && byId(p, `fnote${i}`) !== undefined
  && asList(refs(p)[`flinks${i}`]).includes("anchor")
  && (byId(p, "doc")?.featureMaps?.[`fcontent${i}`] ?? []).length === 2
  && (byId(p, "doc")?.maps?.[`fm${i}`] ?? []).length === 1
  && attrs(p)[`fc${i}`]?.v === 9
  && (byId(p, "doc")?.multiAttributes?.[`fown${i}`] ?? []).map((x) => x?.v ?? x)[0] === "second"
  && asList(refs(p)[`flinks${i}`])[0] === "doc"
  && (byId(p, "doc")?.featureMaps?.[`fcontent${i}`] ?? [])[0]?.feature === "borrowed"
  && keyedByElement(p, `fbye${i}`, `fnote${i}`)?.value?.dat?.v === `f${i}-by-note`;

const checks = [
  [`all ${users} users (separate browser processes) checked out the shared base`, bases.every((b) => b === baseVersion)],
  [`all ${users} users drained to the same server head`, heads.every((h) => h === serverHead?.version)],
  ["converged head carries every user's edit", feats.every((f, i) => attrs(projects[0])[f]?.v === i + 1)],
  ["converged head carries every user's edit in ALL ELEVEN families, not just the attribute",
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
  ["the feature branch was cut from the converged trunk head",
    branch.created?.name === "feature" && branch.created?.head === serverHead?.version],
  ["each process opened a SECOND workspace, based on the branch head",
    branch.bases?.length === users && branch.bases.every((b) => b === branch.created?.head)],
  [`all ${users} processes contended and drained on a NON-DEFAULT branch`,
    branch.heads?.every((h) => h === branch.featureHead?.version)],
  ["the branch head carries every process's edit in all eleven families",
    Array.from({ length: users }, (_, i) => i).every((i) => featureSurvived(branch.projects?.[0], i))],
  [`all ${users} cross-process replicas of the branch are value-equal`,
    branch.projects?.every((p) => norm(p) === norm(branch.projects[0]))],
  ["none of the branch traffic moved trunk's head", branch.trunkHeadAfter?.version === serverHead?.version],
  ["and no process's trunk workspace picked up the branch's commits",
    branch.trunkProjectsAfter?.length === users
      && branch.trunkProjectsAfter.every((p, i) => norm(p) === norm(projects[i]))],
  [`every browser process sees all ${users} peers over its own presence WebSocket`,
    presence.all?.length === users
      && presence.all.every((v) => new Set(v.map((p) => p.user)).size === users)],
  ["each peer is attributed to the process that announced it, at the node that process announced",
    presence.all?.every((v) => identities.every((u, i) => v.some((p) => p.user === u && p.node === `node-u${i}`)))],
  [`a withdrawing process (${presence.leaver}) disappears from every other process's view`,
    presence.afterWithdraw?.length === users - 1
      && presence.afterWithdraw.every((v) => !v.some((p) => p.user === presence.leaver))
      // and only that peer: the remaining processes must still see each other
      && presence.afterWithdraw.every((v) => v.length === users - 1)],
  ["a rejoining process becomes visible again before it is killed (so the kill check is not vacuous)",
    presence.rejoined?.every((v) => v.some((p) => p.user === presence.leaver))],
  [`a browser process KILLED outright (no withdraw frame) also disappears from every other view`,
    presence.afterKill?.length === users - 1
      && presence.afterKill.every((v) => !v.some((p) => p.user === presence.leaver))],
];

console.log("\n=== assertions ===");
let exitCode = 0;
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}

/**
 * Anti-vacuity floor, as in the browser-storage tier. This tier reports `${checks.length}/${checks.length}`, so a shorter list
 * still prints a green, and nobody reads the count once this runs unattended in CI.
 *
 * The soak guard here is on the *actor count* rather than the check count, because `--soak` widens this tier by
 * adding browser processes, not clauses: a run whose `--soak` silently did not take effect would do two users'
 * work and report the same 22/22 as a real soak. A floor, not an exact match, so adding checks never trips it.
 *
 * Both guards read the **command line** rather than `SOAK`, for the reason spelled out in the browser-storage tier: a guard
 * written as `SOAK && …` is skipped entirely by the very defect it exists to catch.
 */
const MINIMUM = 22;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} checks ran, expected at least ${MINIMUM}`);
  exitCode = 1;
}
if (process.argv.includes("--soak") && users < 3) {
  console.log(`\nFAILED: --soak ran only ${users} browser processes; a soak must exceed the 2-process fast path`);
  exitCode = 1;
}
if (exitCode !== 0) {
  for (let i = 1; i < users; i++) {
    for (const d of divergences(projects[0], projects[i])) console.log(`  [replica 0 vs ${i}] ${d}`);
  }
  console.log("\nresult:\n" + JSON.stringify(result, null, 2).slice(0, 2000));
}
console.log(
  exitCode === 0
    ? `\nmulti-process torture: ${checks.length}/${checks.length} checks pass — ${users} users in ${users} separate\n` +
        "Chromium processes (each its own OPFS + IndexedDB + event loop) diverged offline and contended commits against\n" +
        "one live Vellum server, then converged to a single head carrying every user's edit, value-equal across processes;\n" +
        "did the whole contention again on a NON-DEFAULT branch without moving trunk; round-tripped attachments\n" +
        "byte-identically between processes; and carried presence over each process's own WebSocket — including\n" +
        "dropping a peer whose whole browser was killed without a withdraw ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
