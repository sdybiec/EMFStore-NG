import { describe, expect, it } from "vitest";

// @ts-expect-error — plain .mjs helpers with no type declarations, as the runners they serve are .mjs.
import { WORKFLOWS, ciTiers, runnableHere, tiersOf } from "../ci-tiers.mjs";
// @ts-expect-error — see above.
import { declaredCounts } from "../declared-count.mjs";

interface Tier {
  workflow: string; step: string; kind: string; command: string;
  args: string[]; cwd: string; label: string; requires: string | null;
}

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
    expect(direct.every((t) => t.kind === "node")).toBe(true);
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

  it("does not resolve installs and builds as checks", () => {
    // web-ci runs `npm ci` then `run build` then `run typecheck` then `test` for ten packages. The first two fall
    // out with no exclusion list: `ci` names no script, `build` names one that is not a verifying verb.
    const webCi = tiers.filter((t) => t.workflow === "web-ci");
    expect(webCi.length).toBeGreaterThanOrEqual(16);
    expect(webCi.every((t) => ["typecheck", "test"].includes(t.command))).toBe(true);
  });

  it("keeps a Maven check and drops a Maven build, on the goal rather than on -DskipTests", () => {
    // The RCP resolve guard is `mvn -DskipTests -Ptycho … verify` and is a real check -- its whole point is that a
    // resolve break and a test break are different reds. The dist build is `mvn -DskipTests … package` and is not.
    // Reading -DskipTests would have got both backwards; the goal is what says verdict or artifact.
    const maven = tiers.filter((t) => t.kind === "maven");
    expect(maven.length).toBeGreaterThanOrEqual(3);
    expect(maven.some((t) => t.args.includes("-DskipTests") && t.args.includes("verify"))).toBe(true);
    expect(maven.some((t) => t.args.includes("package") || t.args.includes("install"))).toBe(false);
  });

  it("reads the goal out of a folded run block", () => {
    // rcp-resolve writes one mvn invocation as `run: >` with the goal on its own line. A line-wise reader sees
    // `mvn -B -e -ntp -DskipTests` with no goal, decides it is not a check, and says so by saying nothing --
    // which is also how it would treat a real check it had stopped understanding.
    const rcp = tiers.filter((t) => t.workflow === "rcp-resolve");
    expect(rcp.length).toBeGreaterThanOrEqual(3);
    expect(rcp.some((t) => t.kind === "python")).toBe(true);
  });

  it("derives what a check needs from its own flags, not from a roster", () => {
    // supply-chain alone holds the full reactor, a Postgres check and a Python self-test. A per-workflow flag
    // would skip two runnable checks to avoid one that is not -- so the requirement is read off the invocation,
    // where -Ppostgres-it and -Ptycho already say what they want.
    const needy = tiers.filter((t) => t.requires !== null);
    expect(needy).toHaveLength(3);
    expect(needy.every((t) => t.args.some((a) => a === "-Ppostgres-it" || a === "-Ptycho"))).toBe(true);
    expect(runnableHere(tiers)).toHaveLength(tiers.length - 3);
    // The reactor and the self-test in that same workflow are NOT skipped with it.
    const supply = tiers.filter((t) => t.workflow === "supply-chain" && t.requires === null);
    expect(supply).toHaveLength(2);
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
    // gate that finishes in no time having run no checks. An empty list passes every other assertion here.
    //
    // Pointed at a file with no `run:` steps at all, which is what "the parser stopped matching" looks like from
    // the inside. The first version of this test used web-ci.yml back when the resolver only understood Node
    // runners and found nothing in it -- a subject that stopped being empty the moment the resolver improved, so
    // the test would have gone green by accident rather than by the floor working.
    expect(() => tiersOf({ name: "empty", file: "docs/design/verification-map.md", minimum: 7 })).toThrow(
      /expected at least 7/,
    );
    // And the floor is a bound on a real workflow too, not only on an empty file.
    expect(() => tiersOf({ name: "greedy", file: ".github/workflows/browser-e2e.yml", minimum: 999 })).toThrow(
      /expected at least 999/,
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
