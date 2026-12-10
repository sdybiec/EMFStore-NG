// Times the browser engine's merging update (WorkspaceSession.applyIncoming) on a flat library of N books, with
// the transpiled bundle loaded from a given directory, so two builds can be compared. Not a CI tier: a measuring
// tool, one arm per process, and the caller alternates arms (CLAUDE.md, Timing). Each round records one local
// retitle, merges one incoming retitle (of another book, or of the same one for `conflict`), then marks the batch
// committed, so every round merges one pending edit. `encode` times session.project() straight after, which is
// the same whole-project encoding applyIncoming's reply carries; the difference is the merge's own share.
// With `lean` as the sixth argument the session is told to leave the project out of its replies, as WorkspaceHost
// does since update() returns it only on request; `encode` then times the read a caller asking for it would pay.
//   node bench-merge-cost.mjs <bundleDir> <books> <rounds> <disjoint|conflict> [label] [lean]
import vm from "node:vm";
import { readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import { selectBundles } from "./load-bundle.mjs";

const [dir, booksArg, roundsArg, kase, label = dir, mode = "full"] = process.argv.slice(2);
const N = Number(booksArg), ROUNDS = Number(roundsArg), WARM = 5;

const sandbox = {
  CLOSURE_EVAL_PREFILTER: (s) => s, CLOSURE_NO_DEPS: true,
  CLOSURE_UNCOMPILED_DEFINES: { "goog.ENABLE_DEBUG_LOADER": false },
  Math, Date, JSON, Object, Array, String, Number, Boolean, Error, TypeError, RangeError,
  isNaN, isFinite, parseInt, parseFloat, Symbol, Map, Set, WeakMap, RegExp, console,
};
sandbox.globalThis = sandbox; sandbox.self = sandbox; sandbox.window = sandbox;
vm.createContext(sandbox);
for (const f of selectBundles(readdirSync(dir))) vm.runInContext(readFileSync(join(dir, f), "utf8"), sandbox, { filename: f });
const bundle = vm.runInContext("goog.module.get('vellum.MergeCoreBundle')", sandbox);

const s = (v) => ({ k: "s", v });
const el = (id, type, attributes = {}, references = {}) =>
  ({ id, type, attributes, references, maps: {}, featureMaps: {}, multiAttributes: {} });
const ids = Array.from({ length: N }, (_, i) => `b${i}`);
const base = { elements: [el("lib", "Library", { name: s("lib") }, { books: ids }), ...ids.map((id) => el(id, "Book", { title: s("t0") }))] };

const session = bundle.openSession(JSON.stringify(base), "bench", "v0");
if (mode === "lean") session.omitProjectFromReplies();
const title = new Map();
const retitle = (id, v) => {
  const op = { op: "attribute", element: id, feature: "title", oldValue: s(title.get(id) ?? "t0"), newValue: s(v) };
  title.set(id, v);
  return op;
};

const apply = [], encode = [], heap = [];
let status = new Set(), decisions = 0;
for (let r = 0; r < WARM + ROUNDS; r++) {
  const local = (r * 7919) % N;
  const other = kase === "conflict" ? local : (local + N / 2) % N;
  const localOp = retitle(`b${local}`, `L${r}`);
  session.recordAll(JSON.stringify([localOp]));
  // incoming is written against the head, which never saw the local edit: its oldValue is the pre-edit title
  const incoming = { op: "attribute", element: `b${other}`, feature: "title",
    oldValue: s(kase === "conflict" ? localOp.oldValue.v : (title.get(`b${other}`) ?? "t0")), newValue: s(`I${r}`) };
  const t0 = performance.now();
  const out = JSON.parse(session.applyIncoming(JSON.stringify([incoming]), "PreferLocal", `v${r + 1}`));
  const t1 = performance.now();
  session.project();
  const t2 = performance.now();
  if (kase !== "conflict") title.set(`b${other}`, `I${r}`);
  session.markCommitted(`c${r}`); // as if the merged batch were then pushed: each round starts with one pending edit
  status.add(out.status); decisions += out.decisionCount;
  if (r >= WARM) { apply.push(t1 - t0); encode.push(t2 - t1); heap.push(process.memoryUsage().heapUsed / 1e6); }
}
const med = (a) => [...a].sort((x, y) => x - y)[a.length >> 1];
console.log(JSON.stringify({ label, N, kase,
  applyMedian: +med(apply).toFixed(1), applyMin: +Math.min(...apply).toFixed(1), applyMax: +Math.max(...apply).toFixed(1),
  encodeMedian: +med(encode).toFixed(1), heapMB: +med(heap).toFixed(0), status: [...status], decisions }));
