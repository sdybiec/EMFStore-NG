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
 * for what stage two found the first time it ran, and for why it is now empty.
 *
 *   node vellum-engine-mergecore/parity/run-parity.mjs
 */
import { loadMergeCoreBundle, loadFixtures, loadFixtureTexts, loadDigestFixtures } from "./load-bundle.mjs";
// The browser torture tiers' own value-equality oracle, imported rather than reimplemented — the point of
// stage five is to hold *that file* to the shipped canonicaliser, so a copy of it here would prove nothing.
import { normalise } from "../../vellum-client-web/e2e/model-oracle.mjs";

/**
 * Fixtures whose *text* the transpiled engine is known not to reproduce, with the measured reason.
 *
 * <h2>Why this map exists at all</h2>
 * This gate is described everywhere — in its own header, in `the-merge-parity-gates.md`, in the drift note — as
 * establishing **byte-for-byte** agreement. It does not. Every runner compares `JSON.parse`d values, and parsing
 * normalises number formatting, so the strongest thing any of them has ever asserted is *the two engines reach the
 * same model*. That is a real and useful property. It is not the one the sentence claims.
 *
 * <h2>What was measured, and what it cost</h2>
 * `attribute-double-formatting` was added to find out, and the divergence was real. The canonical form is JSON
 * *text*, `Json.writeNumber` rendered a double with `StringBuilder.append(double)` — that is `Double.toString` —
 * and J2CL's emulation of it defers to JavaScript's number-to-string algorithm:
 *
 * ```
 *   attribute          java golden     transpiled engine
 *   whole              1.0             1
 *   exponentLarge      1.0E21          1e+21
 *   exponentSmall      1.0E-7          1e-7
 *   integralExponent   1.0E7           10000000
 *   subnormal          4.9E-324        5e-324
 * ```
 *
 * Four of six values differed, and the first row was the common case: every whole-number double in every model
 * serialised differently in the browser. Tolerable for merging — the values are equal — and fatal for a state
 * digest defined over the same text, which would report two agreeing replicas as drift.
 *
 * **That is fixed at the source rather than tolerated here.** `WireCodec` now carries a double as the decimal
 * string of `Double.doubleToLongBits`, and a long as its own decimal string, so the wire form no longer passes
 * through either runtime's floating-point formatter. The map is empty as a result, and the entry that used to be
 * in it was removed **because this check demanded it**: the fix made the fixture agree, and the run refused to
 * pass until the stale entry was gone. That is the both-directions rule doing its job unprompted, which is a
 * better demonstration of it than the injection that was written to prove it.
 *
 * <h2>The rule</h2>
 * An entry here is a debt, not a licence. The check fails in **both** directions: a fixture listed here that has
 * started agreeing means the divergence was fixed and the entry must go, and a fixture not listed here that has
 * started diverging is a new one. A one-directional version of this check would let the gap widen silently,
 * which is the failure mode the gap itself was an instance of.
 *
 * **An empty map is the correct state, and is not the same as no check.** Every fixture is compared as text on
 * every run; this map only names the ones allowed to disagree, and there are none.
 */
const KNOWN_TEXT_DIVERGENCE = new Map([]);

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

/**
 * Stage three: does the transpiled engine compute the same **state digest** as the JVM?
 *
 * <p>This is the obligation `docs/design/the-browser-digest.md` §4 states in one sentence — *the transpiled
 * engine must produce the identical digest, or the browser tier cannot verify* — and it could not even be asked
 * until two things were true. The canonical form had to be portable, which it was not (three value kinds
 * rendered differently in the two runtimes), and the browser needed a SHA-256 at all, which it did not have
 * because J2CL does not emulate `java.security`.
 *
 * <p>It is a weaker check than it looks, and saying so is the point: these fixtures are constructed so both
 * engines produce the *same bytes*, so a digest over them agrees for the same reason the bytes agree and
 * **never exercises canonicalisation**. What it does prove is that the hash itself is identical across the
 * transpile — which is exactly what was missing. Rule 1 needs cross-order fixtures, which are §7's work.
 */
function runDigestParity(digests, fixtures) {
  const rows = [];
  for (const fixture of fixtures) {
    const want = fixture.expected.mergedDigest;
    if (typeof want !== "string" || !want.startsWith("sha256:")) {
      throw new Error(
        `fixture ${fixture.name} carries no mergedDigest — regenerate the corpus `
          + "(mvn test -Dtest=MergeParityFixturesTest -Dvellum.parity.write=true). A missing golden here would "
          + "otherwise make this stage compare undefined to undefined and report a tick.",
      );
    }
    const got = digests.get(fixture.name);
    rows.push({ name: fixture.name, ok: got === want, want, got });
  }
  return rows;
}

function assertDigestParity(rows) {
  const failed = rows.filter((r) => !r.ok);
  if (failed.length > 0) {
    const detail = failed
      .map((r) => `  ${r.name}\n      java: ${r.want}\n      j2cl: ${r.got}`)
      .join("\n");
    throw new Error(`state-digest parity failed for ${failed.length}/${rows.length} fixtures:\n${detail}`);
  }
}

/**
 * Stage four: does the browser's canonicaliser actually canonicalise?
 *
 * <p>Stage three proves the *hash* crosses the transpile: it digests fixtures whose two sides already agree byte
 * for byte, so it agrees for the same reason the bytes do and never touches rule 1. This stage is the one that
 * does, and it asserts **both halves** of each pair — the same model reached two ways must digest the same, and
 * the two encodings must not be identical, or the fixture proved nothing.
 *
 * <p>The negative controls are the half that matters. "Digests are equal" is trivially achievable by sorting the
 * whole document, which would make the digest blind to an ordering divergence in an *indexed* feature — the
 * thing `ProjectDigest` rule 3 exists to preserve and one of the few things a state digest is uniquely good at
 * catching. So some of these pairs must digest **differently**, and a run where they do not is a failure.
 */
function runCrossOrderParity(bundle, fixtures) {
  const rows = [];
  for (const fixture of fixtures) {
    const leftText = JSON.stringify(fixture.left);
    const rightText = JSON.stringify(fixture.right);
    const left = bundle.digestJson(leftText);
    const right = bundle.digestJson(rightText);

    const problems = [];
    // The fixture's own precondition, re-checked here rather than trusted: if the two sides encode identically
    // the pair is not cross-order at all, and every other assertion below passes for the wrong reason.
    if (leftText === rightText) {
      problems.push("the two sides are byte-identical, so this fixture cannot tell canonicalisation from coincidence");
    }
    if (left !== fixture.expected.leftDigest) {
      problems.push(`left digest differs from the JVM\n      java: ${fixture.expected.leftDigest}\n      j2cl: ${left}`);
    }
    if (right !== fixture.expected.rightDigest) {
      problems.push(`right digest differs from the JVM\n      java: ${fixture.expected.rightDigest}\n      j2cl: ${right}`);
    }
    if ((left === right) !== fixture.expected.digestsEqual) {
      problems.push(
        fixture.expected.digestsEqual
          ? `two routes to the same model digested differently in the browser (rule ${fixture.rule})`
          : `two models differing in an INDEXED feature's order digested the same in the browser — the browser `
            + `canonicaliser is sorting something it must not (rule ${fixture.rule})`,
      );
    }
    rows.push({ name: fixture.name, ok: problems.length === 0, problems });
  }
  return rows;
}

function assertCrossOrderParity(rows) {
  const failed = rows.filter((r) => !r.ok);
  if (failed.length > 0) {
    const detail = failed.map((r) => `  ${r.name}:\n    - ${r.problems.join("\n    - ")}`).join("\n");
    throw new Error(`cross-order digest parity failed for ${failed.length}/${rows.length} pairs:\n${detail}`);
  }
}

/**
 * Stage five: does the **browser torture oracle** mean the same thing by "the same model" as the digest?
 *
 * <p>browser-storage and multi-process answer *are these replicas equal?* with `e2e/model-oracle.mjs`, which holds its own copy of the
 * three canonicalisation rules. Two implementations of one definition is the thing this whole feature exists to
 * detect, and the drift note's §9 kept the value comparison deliberately — but as a **cross-examination**, not
 * as a second authority: two definitions of "the same model" disagreeing is itself a finding.
 *
 * <p>The cross-order corpus is exactly the right input, because it already contains pairs that must agree and
 * pairs that must differ. The oracle has to reach the same verdict on every one. A pair where the digest says
 * "different" and the oracle says "same" is the dangerous direction: it means the torture tiers would call a
 * genuine divergence a convergence and pass.
 */
function runOracleCrossExamination(bundle, fixtures) {
  const rows = [];
  for (const fixture of fixtures) {
    const digestSays = bundle.digestJson(JSON.stringify(fixture.left))
      === bundle.digestJson(JSON.stringify(fixture.right));
    const oracleSays = normalise(fixture.left) === normalise(fixture.right);
    rows.push({
      name: fixture.name,
      ok: digestSays === oracleSays,
      digestSays,
      oracleSays,
      rule: fixture.rule,
    });
  }
  return rows;
}

function assertOracleCrossExamination(rows) {
  const failed = rows.filter((r) => !r.ok);
  if (failed.length > 0) {
    const detail = failed
      .map((r) => `  ${r.name} (${r.rule})\n      digest says ${r.digestSays ? "same" : "different"}; `
        + `the browser torture oracle says ${r.oracleSays ? "same" : "different"}`
        + (r.digestSays === false && r.oracleSays === true
          ? "\n      — the dangerous direction: the torture tiers would call this divergence a convergence"
          : ""))
      .join("\n");
    throw new Error(
      `the browser torture oracle disagrees with the shipped canonicaliser on ${failed.length}/${rows.length} `
        + `pairs:\n${detail}`,
    );
  }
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

// Stage three runs over each fixture's merged project, digested by the transpiled engine.
const digests = new Map();
for (const fixture of fixtures) {
  const merged = JSON.parse(raws.get(fixture.name)).mergedProject;
  digests.set(fixture.name, bundle.digestJson(JSON.stringify(merged)));
}
const digestRows = runDigestParity(digests, fixtures);
const digestsAgreeing = digestRows.filter((r) => r.ok).length;
console.log(`state-digest parity: ${digestsAgreeing}/${digestRows.length} fixtures digest to the Java value`);

// Stage four runs over the cross-order corpus, which is built the opposite way round.
const crossOrder = loadDigestFixtures();
const crossOrderRows = runCrossOrderParity(bundle, crossOrder);
const crossOrderOk = crossOrderRows.filter((r) => r.ok).length;
const controls = crossOrder.filter((f) => !f.expected.digestsEqual).length;
console.log(
  `cross-order digest parity: ${crossOrderOk}/${crossOrderRows.length} pairs canonicalise alike `
    + `(${crossOrder.length - controls} must agree, ${controls} must not)`,
);

// Stage five cross-examines the browser torture oracle against the shipped canonicaliser.
const oracleRows = runOracleCrossExamination(bundle, crossOrder);
const oracleAgreeing = oracleRows.filter((r) => r.ok).length;
console.log(`torture-oracle cross-examination: ${oracleAgreeing}/${oracleRows.length} pairs agree with the digest`);

// Every stage reports, then the run fails once — rather than throwing at the first, which hides the rest.
//
// This is not tidiness. The four stages overlap: a change to the canonicaliser moves the digest, which moves
// `mergedDigest`, which the text stage sees as a byte difference — so the first stage to throw was masking the
// stage that actually named the defect, and a run would say "text divergence" about a canonicalisation bug.
// Twice while building this, an injection looked like it had not landed for exactly that reason.
const failures = [];
for (const assertion of [
  () => assertParity(results),
  () => assertTextParity(textRows),
  () => assertDigestParity(digestRows),
  () => assertCrossOrderParity(crossOrderRows),
  () => assertOracleCrossExamination(oracleRows),
]) {
  try {
    assertion();
  } catch (e) {
    failures.push(e.message);
  }
}

if (failures.length > 0) {
  console.error("\n" + failures.join("\n\n"));
  process.exit(1);
}
console.log(`\nmerge parity gate: ${results.length}/${results.length} fixtures agree with the Java goldens ✓`);
