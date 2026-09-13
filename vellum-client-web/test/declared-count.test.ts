import { describe, expect, it } from "vitest";

// @ts-expect-error — a plain .mjs helper with no type declarations; the runners that use it are .mjs too.
import { declaredCounts, invocation } from "../declared-count.mjs";

/**
 * The helper the browser tiers use to check the count the verification map publishes about them.
 *
 * Every tier calls it at the end of its run, so for eleven of the fifteen it is covered by the run itself. It is
 * covered *here* because of the other four: the TCK contract tiers cannot execute in this tree — `vellum-testkit-web`
 * has not implemented `digestJson`, `canonicalFormJson` or `stateDigest` since they entered the client's interfaces —
 * and wiring a runtime check into four runners nobody can run would otherwise be four claims with no evidence.
 *
 * These tests do not run those tiers. They prove the helper resolves those tiers' rows and would fail on a
 * mismatch, which is a smaller claim, and the smaller claim is the one that can honestly be made.
 */
describe("declared-count", () => {
  const counts = declaredCounts();

  it("derives the invocation from argv, since a runner naming its own row is a third copy of the string", () => {
    expect(invocation(["node", "/x/y/e2e/run-wb.mjs"])).toBe("run-wb.mjs");
    expect(invocation(["node", "/x/y/e2e/run-wb.mjs", "--soak"])).toBe("run-wb.mjs --soak");
  });

  it("separates a flagged run from its base, because --soak changes what runs", () => {
    expect(counts.get("run-wb.mjs")?.count).toBe(42);
    expect(counts.get("run-wb.mjs --soak")?.count).toBe(55);
    expect(counts.get("run-wb.mjs")?.count).not.toBe(counts.get("run-wb.mjs --soak")?.count);
  });

  it("resolves the four contract tiers that cannot run in this tree", () => {
    // The whole reason this file exists. If the testkit is ever fixed these become redundant with the runs
    // themselves, which is the good outcome — delete them then, not before.
    expect(counts.get("run-endpoint-contract.mjs")?.count).toBe(33);
    expect(counts.get("run-gateway-contract.mjs")?.count).toBe(27);
    expect(counts.get("run-blob-contract.mjs")?.count).toBe(9);
    expect(counts.get("run-realtime-contract.mjs")?.count).toBe(11);
  });

  it("reads a count cell that says more after its unit", () => {
    // WC's row is `22 checks, 3 Chromium processes`. A parser that required the cell to end at the unit dropped
    // both WC rows silently — found by printing what it had parsed rather than by it failing, which it did not.
    expect(counts.get("run-wc.mjs")?.count).toBe(22);
    expect(counts.get("run-wc.mjs --soak")?.count).toBe(22);
  });

  it("does not adopt the parity row's trailing check count", () => {
    // `32 merge-parity fixtures ×4 + 18 checks` contains "18 checks", and a parser that scanned the cell rather
    // than anchoring at its start would publish 18 for a tier ParityCorpusCountTest already owns.
    expect([...counts.values()].some((v) => v.count === 18)).toBe(false);
  });

  it("rejects a table that answers the same question twice", () => {
    const doubled = [
      "| WB soak | `e2e/run-wb.mjs --soak` | 55 checks |",
      "| WB soak again | `run-wb.mjs --soak` | 61 checks |",
    ].join("\n");
    expect(() => declaredCounts(doubled)).toThrow(/more than once/);
  });
});
