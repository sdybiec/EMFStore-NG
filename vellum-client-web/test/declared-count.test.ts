import { describe, expect, it } from "vitest";

// @ts-expect-error — a plain .mjs helper with no type declarations; the runners that use it are .mjs too.
import { declaredCounts, invocation } from "../declared-count.mjs";

/**
 * The helper the browser tiers use to check the count the verification map publishes about them.
 *
 * Every tier calls it at the end of its run, so all fifteen cover it by running. This file covers what a run does
 * not: the parser's edges, each of which was a real near-miss rather than a hypothetical.
 *
 * It was written for a different reason. When the check was wired, four of the fifteen — the TCK contract tiers —
 * could not execute at all, because `vellum-testkit-web` had stopped typechecking, and four runtime checks in
 * runners nobody can run would have been four claims with no evidence. That is fixed and those tiers run, so the
 * test asserting their rows resolve has been replaced by the runs themselves. The edge cases below stay: no tier
 * run would have caught the parser silently dropping multi-process or silently adopting the parity row's 18.
 */
describe("declared-count", () => {
  const counts = declaredCounts();

  it("derives the invocation from argv, since a runner naming its own row is a third copy of the string", () => {
    expect(invocation(["node", "/x/y/e2e/run-browser-storage.mjs"])).toBe("run-browser-storage.mjs");
    expect(invocation(["node", "/x/y/e2e/run-browser-storage.mjs", "--soak"])).toBe("run-browser-storage.mjs --soak");
  });

  it("separates a flagged run from its base, because --soak changes what runs", () => {
    expect(counts.get("run-browser-storage.mjs")?.count).toBe(42);
    expect(counts.get("run-browser-storage.mjs --soak")?.count).toBe(55);
    expect(counts.get("run-browser-storage.mjs")?.count).not.toBe(counts.get("run-browser-storage.mjs --soak")?.count);
  });

  it("reads a count cell that says more after its unit", () => {
    // the multi-process tier's row is `22 checks, 3 Chromium processes`. A parser that required the cell to end at the unit dropped
    // both multi-process rows silently — found by printing what it had parsed rather than by it failing, which it did not.
    expect(counts.get("run-multi-process.mjs")?.count).toBe(22);
    expect(counts.get("run-multi-process.mjs --soak")?.count).toBe(22);
  });

  it("does not adopt the parity row's trailing check count", () => {
    // `32 merge-parity fixtures ×4 + 18 checks` contains "18 checks", and a parser that scanned the cell rather
    // than anchoring at its start would publish 18 for a tier ParityCorpusCountTest already owns.
    //
    // This used to assert that NO row counts 18, which was a proxy for the claim and stopped being true of the tree
    // the day a real tier did: run-project-settings.mjs runs 18 checks. Stated as what it means instead — no parity
    // row is adopted at all, and the one 18 there is belongs to the tier whose row says so. An unanchored parser
    // still fails it, by adding a parity entry.
    expect([...counts.keys()].filter((k) => k.includes("parity"))).toEqual([]);
    expect([...counts.entries()].filter(([, v]) => v.count === 18).map(([k]) => k)).toEqual(["run-project-settings.mjs"]);
  });

  it("rejects a table that answers the same question twice", () => {
    const doubled = [
      "| browser-storage soak | `e2e/run-browser-storage.mjs --soak` | 55 checks |",
      "| browser-storage soak again | `run-browser-storage.mjs --soak` | 61 checks |",
    ].join("\n");
    expect(() => declaredCounts(doubled)).toThrow(/more than once/);
  });
});
