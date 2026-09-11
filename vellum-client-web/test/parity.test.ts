import { readdirSync, readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { loadFixtures as sharedLoadFixtures } from "../../vellum-engine-mergecore/parity/load-bundle.mjs";
import {
  assertParity,
  jsonEqual,
  runMergeParity,
  type MergeEngineUnderTest,
  type MergeFixture,
  type MergeRequest,
} from "../src/parity/runner.js";

const FIXTURE_DIR = fileURLToPath(new URL("../parity/merge/", import.meta.url));

/** The corpus is the directory of `*.json` fixtures — several Java generators contribute to it independently. */
function fixtureNames(): string[] {
  return readdirSync(FIXTURE_DIR)
    .filter((f) => f.endsWith(".json"))
    .map((f) => f.replace(/\.json$/, ""))
    .sort();
}

/**
 * The corpus, loaded through the **shared** loader rather than a local re-read.
 *
 * <p>This file had its own `loadFixtures` — `readdirSync` plus `JSON.parse` — and the only thing it asserted
 * about the result was `length > 0`. The Node-side runners load the same directory through
 * `load-bundle.mjs`, which requires at least 19 fixtures, all eleven operation families, all thirteen value
 * kinds, and the two named facet controls. So two consumers of one corpus disagreed about what a corpus is,
 * and this one would have passed over a single fixture.
 *
 * <p>Not vacuous — `> 0` is a real floor — but a weaker duplicate of a definition that already exists, which is
 * how the two browser tiers' `JSON.stringify` equality checks drifted apart before they were consolidated into
 * `model-oracle.mjs`. One definition, imported, so the floors cannot diverge again by being maintained twice.
 */
function loadFixtures(): MergeFixture[] {
  return sharedLoadFixtures() as MergeFixture[];
}

const fixtures = loadFixtures();

describe("merge parity fixtures (golden corpus)", () => {
  it("loads a non-empty corpus whose fixture names match their files", () => {
    expect(fixtures.length).toBeGreaterThan(0);
    expect(fixtures.map((f) => f.name).sort()).toEqual(fixtureNames());
  });

  it("every fixture is well-formed (scenario inputs + a byte-exact expected result)", () => {
    for (const fixture of fixtures) {
      expect(typeof fixture.name).toBe("string");
      expect(["PreferLocal", "PreferIncoming", "AbortOnHardConflict"]).toContain(fixture.policy);
      expect(fixture.base).toBeTypeOf("object");
      expect(Array.isArray(fixture.local)).toBe(true);
      expect(Array.isArray(fixture.incoming)).toBe(true);
      expect(["MERGED", "ABORTED"]).toContain(fixture.expected.status);
      expect(fixture.expected.decisionCount).toBeTypeOf("number");
      expect(fixture.expected.mergedProject).toBeTypeOf("object");
      expect(Array.isArray(fixture.expected.mergedPending)).toBe(true);
    }
  });

  it("the committed bytes parse back to exactly what they serialize (canonical wire JSON)", () => {
    for (const fixture of fixtures) {
      const raw = readFileSync(`${FIXTURE_DIR}${fixture.name}.json`, "utf8").trim();
      // The Java generator wrote compact, insertion-ordered JSON; re-parsing yields the same structure.
      expect(jsonEqual(JSON.parse(raw), fixture)).toBe(true);
    }
  });
});

/** An engine that simply returns each fixture's own golden result — the transpiled engine, when correct, agrees. */
function goldenEngine(all: MergeFixture[]): MergeEngineUnderTest {
  const byKey = new Map(all.map((f) => [key(f.base, f.local, f.incoming, f.policy), f.expected]));
  return {
    merge(request: MergeRequest) {
      const found = byKey.get(key(request.base, request.local, request.incoming, request.policy));
      if (!found) throw new Error("no fixture for request");
      return found;
    },
  };
}

function key(base: unknown, local: unknown, incoming: unknown, policy: string): string {
  return JSON.stringify([base, local, incoming, policy]);
}

describe("runMergeParity harness", () => {
  it("passes when the engine reproduces every golden result", async () => {
    const results = await runMergeParity(goldenEngine(fixtures), fixtures);
    expect(results.every((r) => r.ok)).toBe(true);
    expect(() => assertParity(results)).not.toThrow();
  });

  it("flags the exact fields an engine gets wrong", async () => {
    const wrong: MergeEngineUnderTest = {
      merge: (request) => {
        const golden = goldenEngine(fixtures).merge(request) as MergeFixture["expected"];
        return { ...golden, decisionCount: golden.decisionCount + 1, mergedPending: [{ tampered: true }] };
      },
    };
    const results = await runMergeParity(wrong, fixtures);
    expect(results.every((r) => !r.ok)).toBe(true);
    for (const r of results) {
      expect(r.mismatches).toContain("decisionCount");
      expect(r.mismatches).toContain("mergedPending");
      expect(r.mismatches).not.toContain("mergedProject"); // that field was left correct
    }
    expect(() => assertParity(results)).toThrow(/parity gate failed/);
  });

  it("detects a mergedProject disagreement specifically", async () => {
    const wrong: MergeEngineUnderTest = {
      merge: (request) => ({ ...(goldenEngine(fixtures).merge(request) as MergeFixture["expected"]), mergedProject: {} }),
    };
    const results = await runMergeParity(wrong, fixtures);
    expect(results.every((r) => r.mismatches.includes("mergedProject"))).toBe(true);
  });
});

describe("jsonEqual", () => {
  it("compares nested structures by value, order-sensitive for arrays", () => {
    expect(jsonEqual({ a: [1, { b: 2 }] }, { a: [1, { b: 2 }] })).toBe(true);
    expect(jsonEqual([1, 2], [2, 1])).toBe(false);
    expect(jsonEqual({ a: 1 }, { a: 1, b: 2 })).toBe(false);
    expect(jsonEqual(null, {})).toBe(false);
  });
});
