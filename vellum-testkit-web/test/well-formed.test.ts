import { describe, expect, it } from "vitest";
import { expectWellFormed, structuralProblems } from "../src/index.js";
// The rules this repository's browser soaks judge a model by; `structuralProblems` is held to them here.
import { wellFormed as oracle } from "../../vellum-client-web/e2e/model-oracle.mjs";
import { loadFixtures } from "../../vellum-engine-mergecore/parity/load-bundle.mjs";

const el = (id: string, extra: Record<string, unknown> = {}) => ({ id, type: "T", attributes: {}, references: {}, maps: {}, featureMaps: {}, ...extra });
const ref = (id: string) => ({ ref: id });

/** One model per rule, each breaking exactly that rule. */
const BROKEN: Array<{ name: string; project: unknown; problem: string }> = [
  { name: "a dangling reference", project: { elements: [el("a", { references: { r: ["gone"] } })] }, problem: "a references absent gone" },
  {
    name: "a dangling feature-map entry",
    project: { elements: [el("a", { featureMaps: { mixed: [{ feature: "held", value: ref("gone") }] } })] },
    problem: "a.mixed feature-map entry references absent gone",
  },
  {
    name: "a dangling map value",
    project: { elements: [el("a", { maps: { m: [{ key: { k: "s", v: "k" }, value: ref("gone") }] } })] },
    problem: "a.m map value references absent gone",
  },
  {
    name: "a dangling map key",
    project: { elements: [el("a", { maps: { m: [{ key: { k: "ref", v: "gone" }, value: { dat: { k: "s", v: "x" } } }] } })] },
    problem: "a.m map key references absent gone",
  },
  { name: "a repeated reference target", project: { elements: [el("a", { references: { r: ["b", "b"] } }), el("b")] }, problem: "a.r names a target twice" },
  {
    name: "a repeated map key, whatever its field order",
    project: { elements: [el("a", { maps: { m: [{ key: { k: "s", v: "k" }, value: { dat: 1 } }, { key: { v: "k", k: "s" }, value: { dat: 2 } }] } })] },
    problem: 'a.m names the key {"k":"s","v":"k"} twice',
  },
  { name: "a single-valued reference holding two", project: { elements: [el("a", { references: { one: ["b", "c"] } }), el("b"), el("c")] }, problem: "a.one holds 2 targets" },
  {
    name: "a unique feature-map member held twice",
    project: { elements: [el("a", { featureMaps: { mixed: [{ feature: "held", value: ref("b") }, { feature: "held", value: ref("b") }] } }), el("b")] },
    problem: 'a.mixed holds held {"ref":"b"} twice',
  },
];
const RULES = { singleValued: ["one"], uniqueFeatureMapMembers: ["held"] };
const ORACLE_RULES = { singleValuedFeatures: new Set(["one"]), uniqueFeatureMapMembers: new Set(["held"]) };

describe("structuralProblems", () => {
  it.each(BROKEN)("finds $name, in the words the browser soaks use", ({ project, problem }) => {
    expect(structuralProblems(project, RULES)).toEqual([problem]);
    expect(oracle(project, ORACLE_RULES)).toBe(problem);
  });

  it("checks the named rules only when they are named", () => {
    expect(structuralProblems(BROKEN[6]!.project)).toEqual([]);
    expect(structuralProblems(BROKEN[7]!.project)).toEqual([]);
  });

  it("reports every problem, where the soaks' oracle stops at the first", () => {
    const both = { elements: [el("a", { references: { r: ["gone"], s: ["b", "b"] } }), el("b")] };
    expect(structuralProblems(both)).toEqual(["a references absent gone", "a.s names a target twice"]);
    expect(oracle(both)).toBe("a references absent gone");
  });

  it("agrees with the soaks' oracle on every state of the merge-parity corpus", () => {
    // Every base and every merged result the parity gates hold the engine to: all sound, by both readers.
    const fixtures = loadFixtures() as Array<{ name: string; base: unknown; expected: { mergedProject: unknown } }>;
    expect(fixtures.length).toBeGreaterThanOrEqual(19);
    for (const fixture of fixtures) {
      for (const [which, state] of [["base", fixture.base], ["merged", fixture.expected.mergedProject]] as const) {
        expect(structuralProblems(state)[0] ?? null, `${fixture.name} ${which}`).toBe(oracle(state));
      }
    }
  });
});

describe("expectWellFormed", () => {
  it("passes a sound model and throws listing every problem of a broken one, by name", () => {
    expectWellFormed({ elements: [el("a"), el("b", { references: { r: ["a"] } })] });
    const broken = { elements: [el("a", { references: { r: ["gone"], s: ["b", "b"] } }), el("b")] };
    expect(() => expectWellFormed(broken, { what: "head" }))
      .toThrow("head is not well-formed (2 problem(s)):\n  a references absent gone\n  a.s names a target twice");
  });
});
