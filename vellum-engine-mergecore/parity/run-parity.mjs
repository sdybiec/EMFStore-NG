/**
 * Node parity harness (ADR 0015 phase 2.8): loads the J2CL-transpiled merge core (see `load-bundle.mjs`), wraps its
 * `vellum.MergeCoreBundle.mergeJson` as the `engine` the browser parity runner expects, replays every golden fixture
 * under `vellum-client-web/parity/merge/`, and asserts agreement. Because the transpiled engine runs the *same*
 * `Merger` + `WireCodec` the goldens were generated with, agreement must be exact — any mismatch fails the gate with a
 * non-zero exit.
 *
 * <p>The run has two stages, and they ask different questions. **Stage one compares values** (`JSON.parse`d on both
 * sides) — the same comparison the other four runners and `runner.ts` make, and the one that says the browser merges
 * to the same model. **Stage two compares text**, which nothing here did before: `JSON.parse` normalises number
 * formatting, so the value comparison is structurally incapable of seeing a serialisation divergence, and the
 * "byte-for-byte" claim this gate is quoted for was never the claim it enforced. See `KNOWN_TEXT_DIVERGENCE` below
 * for what stage two found the first time it ran.
 *
 *   node vellum-engine-mergecore/parity/run-parity.mjs
 */
import { loadMergeCoreBundle, loadFixtures, loadFixtureTexts } from "./load-bundle.mjs";

/**
 * Fixtures whose *text* the transpiled engine is known not to reproduce, with the measured reason.
 *
 * <h2>Why this map exists at all</h2>
 * This gate is described everywhere — in its own header, in `the-merge-parity-gates.md`, in the drift note — as
 * establishing **byte-for-byte** agreement. It does not. Every runner compares `JSON.parse`d values, and parsing
 * normalises number formatting, so the strongest thing any of them has ever asserted is *the two engines reach the
 * same model*. That is a real and useful property. It is not the one the sentence claims.
 *
 * <h2>What was measured</h2>
 * `attribute-double-formatting` was added to find out, and the divergence is real. The canonical form is JSON
 * *text*, `Json.writeNumber` renders a double with `StringBuilder.append(double)` — that is `Double.toString` —
 * and J2CL's emulation of it defers to JavaScript's number-to-string algorithm:
 *
 * ```
 *   attribute          java golden     transpiled engine
 *   whole              1.0             1
 *   exponentLarge      1.0E21          1e+21
 *   exponentSmall      1.0E-7          1e-7
 *   integralExponent   1.0E7           10000000
 *   subnormal          4.9E-324        5e-324
 *   scale / fraction   2.5 / 0.1…      identical  (the controls)
 * ```
 *
 * Four of six values differ, and the first row is the common case: **every whole-number double in every model
 * serialises differently in the browser.** For the merge gate that is tolerable — the values are equal and the
 * merge is correct. For the state digest defined over this same text it is not: two replicas that agree would
 * digest differently and be reported as drift.
 *
 * <h2>The rule</h2>
 * An entry here is a debt, not a licence. The check fails in **both** directions: a fixture listed here that has
 * started agreeing means the divergence was fixed and the entry must go, and a fixture not listed here that has
 * started diverging is a new one. A one-directional version of this check would let the gap widen silently,
 * which is the failure mode the gap itself is an instance of.
 */
const KNOWN_TEXT_DIVERGENCE = new Map([
  [
    "attribute-double-formatting",
    "Double.toString: J2CL's emulation writes JavaScript's number format (1.0 -> 1, 1.0E21 -> 1e+21, "
      + "4.9E-324 -> 5e-324). See docs/design/the-browser-digest.md §3.",
  ],
]);

// The value comparison is inlined (not imported from `vellum-client-web/dist`, which is git-ignored) so this harness
// runs from a fresh checkout with no TS build. It mirrors `vellum-client-web/src/parity/runner.ts` exactly; the text
// stage below is additional and has no counterpart there.
async function runMergeParity(engine, fixtures) {
  const results = [];
  for (const fixture of fixtures) {
    const output = await engine.merge({
      base: fixture.base,
      local: fixture.local,
      incoming: fixture.incoming,
      policy: fixture.policy,
    }, fixture.name);
    const mismatches = [];
    if (output.status !== fixture.expected.status) mismatches.push("status");
    if (output.decisionCount !== fixture.expected.decisionCount) mismatches.push("decisionCount");
    if (!jsonEqual(output.mergedProject, fixture.expected.mergedProject)) mismatches.push("mergedProject");
    if (!jsonEqual(output.mergedPending, fixture.expected.mergedPending)) mismatches.push("mergedPending");
    results.push({ name: fixture.name, ok: mismatches.length === 0, mismatches });
  }
  return results;
}

function assertParity(results) {
  const failed = results.filter((r) => !r.ok);
  if (failed.length > 0) {
    const detail = failed.map((r) => `${r.name} (${r.mismatches.join(", ")})`).join("; ");
    throw new Error(`merge parity gate failed for ${failed.length}/${results.length} fixtures: ${detail}`);
  }
}

function jsonEqual(a, b) {
  if (a === b) return true;
  if (a === null || b === null || typeof a !== typeof b) return false;
  if (Array.isArray(a) || Array.isArray(b)) {
    if (!Array.isArray(a) || !Array.isArray(b) || a.length !== b.length) return false;
    return a.every((item, i) => jsonEqual(item, b[i]));
  }
  if (typeof a === "object") {
    const keys = Object.keys(a);
    if (keys.length !== Object.keys(b).length) return false;
    return keys.every((k) => Object.prototype.hasOwnProperty.call(b, k) && jsonEqual(a[k], b[k]));
  }
  return false;
}

/**
 * The exact text of a fixture's `expected` object, sliced out of the committed file without parsing it.
 *
 * <p>`expected` is the generator's last key, so the slice runs from the marker to the closing brace. That is an
 * assumption about `MergeParityFixturesTest`'s output, and an assumption a check depends on has to be checked:
 * the slice is parsed back and compared to the fixture's own `expected` value. If the generator ever moves the
 * key, this throws instead of quietly comparing the engine's output against the wrong substring — which would
 * fail confusingly at best, and at worst compare two things that are both wrong in the same way.
 */
function expectedText(fileText, fixture) {
  const marker = '"expected":';
  const stripped = fileText.trim();
  const at = stripped.indexOf(marker);
  if (at < 0 || !stripped.endsWith("}")) {
    throw new Error(`cannot locate the expected object's text in fixture ${fixture.name}`);
  }
  const slice = stripped.slice(at + marker.length, stripped.length - 1);
  const complaint =
    `the 'expected' text slice does not reparse to the fixture's expected value (${fixture.name}) — the `
    + "generator's key order changed, so this text comparison is looking at the wrong bytes";
  let reparsed;
  try {
    reparsed = JSON.parse(slice);
  } catch (e) {
    throw new Error(`${complaint}\n  (${e.message})`);
  }
  if (!jsonEqual(reparsed, fixture.expected)) {
    throw new Error(complaint);
  }
  return slice;
}

/**
 * Stage two: does the transpiled engine write the same **text** the Java generator wrote?
 *
 * <p>Stage one compares values, which is what the browser needs to be correct about merging. This compares the
 * bytes, which is what anything defined over the serialisation — the state digest, above all — needs. They are
 * different questions and this gate has only ever asked the first one.
 */
function runTextParity(raws, fixtures, texts) {
  // A declared divergence naming a fixture that no longer exists is never visited by the loop below, so deleting
  // the fixture would retire the finding without retiring the entry — and the gate would go quiet about a
  // divergence that is still in the engine. The corpus floor does not cover this: it is a count, and this fixture
  // is one of twenty.
  const names = new Set(fixtures.map((f) => f.name));
  const orphans = [...KNOWN_TEXT_DIVERGENCE.keys()].filter((n) => !names.has(n));
  if (orphans.length > 0) {
    throw new Error(
      `KNOWN_TEXT_DIVERGENCE names fixtures that are not in the corpus: ${orphans.join(", ")} — either the `
        + "fixture was deleted (restore it; the divergence it pins is still real) or it was renamed",
    );
  }

  const rows = [];
  for (const fixture of fixtures) {
    const want = expectedText(texts.get(fixture.name), fixture);
    const got = raws.get(fixture.name);
    const agrees = got === want;
    const expectedToDiverge = KNOWN_TEXT_DIVERGENCE.has(fixture.name);
    rows.push({
      name: fixture.name,
      agrees,
      expectedToDiverge,
      ok: agrees !== expectedToDiverge,
      want,
      got,
    });
  }
  return rows;
}

function assertTextParity(rows) {
  const surprises = rows.filter((r) => !r.ok);
  if (surprises.length === 0) {
    return;
  }
  const lines = surprises.map((r) =>
    r.agrees
      ? `  ${r.name}: listed as a known text divergence but now agrees — delete its KNOWN_TEXT_DIVERGENCE entry`
      : `  ${r.name}: new text divergence\n      java: ${r.want}\n      j2cl: ${r.got}`,
  );
  throw new Error(`merge text-parity gate failed for ${surprises.length} fixture(s):\n${lines.join("\n")}`);
}

const bundle = loadMergeCoreBundle();
const raws = new Map();
const engine = {
  async merge({ base, local, incoming, policy }, name) {
    const out = bundle.mergeJson(JSON.stringify(base), JSON.stringify(local), JSON.stringify(incoming), policy);
    raws.set(name, out);
    return JSON.parse(out);
  },
};

const fixtures = loadFixtures();
const results = await runMergeParity(engine, fixtures);
for (const r of results) {
  console.log(`${r.ok ? "PASS" : "FAIL"}  ${r.name}${r.ok ? "" : "  (" + r.mismatches.join(", ") + ")"}`);
}

const textRows = runTextParity(raws, fixtures, loadFixtureTexts());
const diverging = textRows.filter((r) => !r.agrees);
console.log(
  `\ntext parity: ${textRows.length - diverging.length}/${textRows.length} fixtures reproduce the Java bytes`
    + (diverging.length ? `; ${diverging.length} known divergence(s):` : ""),
);
for (const r of diverging) {
  console.log(`  ${r.name} — ${KNOWN_TEXT_DIVERGENCE.get(r.name) ?? "UNDECLARED"}`);
}

try {
  assertParity(results);
  assertTextParity(textRows);
  console.log(`\nmerge parity gate: ${results.length}/${results.length} fixtures agree with the Java goldens ✓`);
} catch (e) {
  console.error("\n" + e.message);
  process.exit(1);
}
