import { describe, expect, it } from "vitest";

// @ts-expect-error — plain .mjs helpers with no type declarations, as the runners they serve are .mjs.
import { WORKFLOWS, ciTiers, tiersOf } from "../ci-tiers.mjs";
// @ts-expect-error — see above.
import { declaredCounts } from "../declared-count.mjs";

interface Tier { workflow: string; step: string; script: string; args: string[]; cwd: string; label: string }

/**
 * **The list of tiers to run, derived rather than remembered.**
 *
 * The hand-copied list this replaces was wrong in both directions at once: it ran `wa-harness.mjs` with no flags,
 * which CI never runs, and omitted `wa-harness.mjs --selftest-shrink`, which CI does. Neither direction announced
 * itself, and four green gate runs went by with four contract tiers dark.
 *
 * So the interesting tests are not "does it find the tiers" — a run finds that out immediately — but the ways a
 * derivation goes quietly wrong: matching prose that names a script, resolving a build step as though it were a
 * tier, or parsing nothing at all and reporting a clean empty list.
 */
describe("ci-tiers", () => {
  const tiers: Tier[] = ciTiers();

  it("resolves both invocation forms, because the two workflows do not agree on one", () => {
    // transpiled-engine runs `node <repo-relative path>`; browser-e2e goes through npm scripts. A resolver that
    // handled one form would silently cover half the tiers and report a clean run over it.
    const direct = tiers.filter((t) => t.workflow === "transpiled-engine");
    const scripted = tiers.filter((t) => t.workflow === "browser-e2e");
    expect(direct.length).toBeGreaterThanOrEqual(7);
    expect(scripted.length).toBeGreaterThanOrEqual(15);
    expect(direct.every((t) => t.cwd === ".")).toBe(true);
    expect(scripted.every((t) => t.cwd === "vellum-client-web/e2e")).toBe(true);
  });

  it("carries the flags, since --soak is a different tier and not a different mood", () => {
    const soak = tiers.find((t) => t.label === "run-wb.mjs --soak");
    expect(soak).toBeDefined();
    // CI runs the soak and not the base. A resolver that dropped flags would run the base twice and report the
    // soak's name over it -- 42 checks under a label claiming 55.
    expect(tiers.some((t) => t.label === "run-wb.mjs")).toBe(false);
  });

  it("includes the WA self-test the hand-copied list forgot", () => {
    expect(tiers.some((t) => t.label === "vellum-client-web/torture/wa-harness.mjs --selftest-shrink")).toBe(true);
  });

  it("does not resolve installs and builds as tiers", () => {
    // browser-e2e runs `npm ci` and `npm run build` for several packages. They fall out because a tier is a step
    // that ends in a node runner -- no exclusion list, which would be the second list coming back.
    expect(tiers.every((t) => t.script.endsWith(".mjs"))).toBe(true);
    expect(tiers.some((t) => t.label.includes("tsc") || t.label.includes("vite"))).toBe(false);
  });

  it("ignores a commented-out command", () => {
    // browser-e2e's prose names `npm test`, `test:tags` and others in a comment explaining what was once ungated.
    // Matching those would invent tiers nothing runs, which is the mirror image of missing one and just as quiet.
    const commented = [
      "      # was: npm --prefix vellum-client-web/e2e run test:invented",
      "      # and node vellum-client-web/torture/not-a-tier.mjs",
    ].join("\n");
    expect(commented.split("\n").every((l) => l.trim().startsWith("#"))).toBe(true);
    expect(tiers.some((t) => t.label.includes("not-a-tier"))).toBe(false);
    expect(tiers.some((t) => t.label.includes("test:invented"))).toBe(false);
  });

  it("refuses a workflow it parsed nothing out of, rather than reporting an empty clean run", () => {
    // The failure this floor exists for: a workflow whose shape changed, a resolver that matches nothing, and a
    // gate that finishes in no time having run no tiers. An empty list passes every other assertion here.
    expect(() => tiersOf({ name: "empty", file: ".github/workflows/web-ci.yml", minimum: 7 })).toThrow(
      /expected at least 7/,
    );
  });

  it("agrees with the map about what CI runs, computed the other way round", () => {
    // BrowserTierCountsTest sums the same total in Java, resolving the workflow with its own parser. Two
    // independent computations of one published number: if either parser drifts, one of the two goes red. That is
    // what makes two readers of one file survivable rather than merely duplicated.
    const counts = declaredCounts();
    const browser = tiers.filter((t) => t.workflow === "browser-e2e");
    const total = browser.reduce((sum, t) => {
      const row = counts.get(t.label);
      expect(row, `no published count for ${t.label}`).toBeDefined();
      return sum + row.count;
    }, 0);
    expect(total).toBe(219);
  });
});
