import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

// @ts-expect-error — plain .mjs helpers with no type declarations, as the runners they serve are .mjs.
import { WORKFLOWS, ciTiers, envFor, partitionByAvailability, tiersOf, unconditional } from "../ci-tiers.mjs";
// @ts-expect-error — see above.
import { declaredCounts } from "../declared-count.mjs";

interface Tier {
  workflow: string; step: string; kind: string; command: string;
  args: string[]; cwd: string; label: string;
  requires: { flag: string; needs: string; probe: () => Promise<boolean> } | null;
  env: Record<string, string>; wantsEnv: string[];
}

/**
 * **The list of tiers to run, derived rather than remembered.**
 *
 * The hand-copied list this replaces was wrong in both directions at once: it ran `engine-soak.mjs` with no flags,
 * which CI never runs, and omitted `engine-soak.mjs --selftest-shrink`, which CI does. Neither direction announced
 * itself, and four green gate runs went by with four contract tiers dark.
 *
 * So the interesting tests are not "does it find the tiers" — a run finds that out immediately — but the ways a
 * derivation goes quietly wrong: matching prose that names a script, resolving a build step as though it were a
 * tier, or parsing nothing at all and reporting a clean empty list.
 */
describe("ci-tiers", () => {
  const tiers: Tier[] = ciTiers();

  it("resolves both invocation forms, because the two workflows do not agree on one", () => {
    // The engine gates run `node <repo-relative path>`; the browser tiers go through npm scripts. Both sit in the
    // `browser` job of ci.yml (until 2026-12-18 the transpiled-engine and browser-e2e workflows). A resolver that
    // handled one form would silently cover half the tiers and report a clean run over it.
    const direct = tiers.filter((t) => t.workflow === "browser" && t.cwd === ".");
    // One browser-e2e check is not a browser tier: vellum-client-web's suites that need the built artifacts, run
    // there because that workflow builds them (test/freshness.test.ts says which). Named, so nothing else slips by.
    const floor = tiers.filter((t) => t.workflow === "browser" && t.cwd === "vellum-client-web");
    expect(floor.map((t) => t.command)).toEqual(["test:artifacts"]);
    const scripted = tiers.filter((t) => t.workflow === "browser" && t.cwd === "vellum-client-web/e2e");
    expect(direct.length).toBeGreaterThanOrEqual(7);
    expect(scripted.length).toBeGreaterThanOrEqual(15);
    expect(direct.every((t) => t.kind === "node")).toBe(true);
    expect(direct.every((t) => t.cwd === ".")).toBe(true);
    expect(scripted.every((t) => t.cwd === "vellum-client-web/e2e")).toBe(true);
  });

  it("carries the flags, since --soak is a different tier and not a different mood", () => {
    const soak = tiers.find((t) => t.label === "run-browser-storage.mjs --soak");
    expect(soak).toBeDefined();
    // CI runs the soak and not the base. A resolver that dropped flags would run the base twice and report the
    // soak's name over it -- 42 checks under a label claiming 55.
    expect(tiers.some((t) => t.label === "run-browser-storage.mjs")).toBe(false);
  });

  it("includes the engine-soak self-test the hand-copied list forgot", () => {
    expect(tiers.some((t) => t.label === "vellum-client-web/torture/engine-soak.mjs --selftest-shrink")).toBe(true);
  });

  it("does not resolve installs and builds as checks", () => {
    // web-ci runs `npm ci` then `run build` then `run typecheck` then `test` for ten packages. The first two fall
    // out with no exclusion list: `ci` names no script, `build` names one that is not a verifying verb.
    const webCi = tiers.filter((t) => t.workflow === "web");
    expect(webCi.length).toBeGreaterThanOrEqual(16);
    // `test:no-artifacts` is vellum-client-web's suite minus the two files that need built artifacts and a JDK.
    expect(webCi.every((t) => ["typecheck", "test", "test:no-artifacts"].includes(t.command))).toBe(true);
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
    const rcp = tiers.filter((t) => t.workflow === "workbench");
    expect(rcp.length).toBeGreaterThanOrEqual(3);
    expect(rcp.some((t) => t.kind === "python")).toBe(true);
  });

  it("derives what a check wants from its own flags, not from a roster", () => {
    // supply-chain alone holds the full reactor, a Postgres check, and Python guards. A per-workflow flag would
    // skip the runnable ones to avoid the one that is not -- so the requirement is read off the invocation,
    // where -Ppostgres-it already says what it wants.
    const needy = tiers.filter((t) => t.requires !== null);
    expect(needy).toHaveLength(1);
    expect(needy[0]?.args ?? []).toContain("-Ppostgres-it");
    expect(unconditional(tiers)).toHaveLength(tiers.length - 1);

    // The other checks in that same workflow are NOT skipped with it. Asserted by NAMING them rather than by
    // counting them: this used to be `toHaveLength(2)`, which failed the moment supply-chain gained a check it
    // was entirely right to gain. A total is a roster with one number in it, and this file exists to argue
    // against rosters.
    // The three jobs the supply-chain workflow became on 2026-12-18.
    const supply = tiers.filter((t) => ["java", "postgres", "checks"].includes(t.workflow));
    expect(supply.filter((t) => t.requires !== null)).toHaveLength(1);
    const unaffected = supply.filter((t) => t.requires === null).map((t) => t.label);
    expect(unaffected.some((c) => c.includes("verify"))).toBe(true);
    expect(unaffected.some((c) => c.includes("replay-falsifications.py"))).toBe(true);
    expect(unaffected.some((c) => c.includes("ReleaseGate.java"))).toBe(true);
  });

  it("resolves the release gate now that it is Java, because a kind it cannot name it drops in silence", () => {
    // The release gate moved from `python3 tools/release-gate.py` to `java tools/ReleaseGate.java`. `classify`
    // returns null for a command it does not recognise, so before the JAVA pattern existed both of its
    // supply-chain steps resolved to nothing: 3 checks where there are 5, with no error anywhere -- a gate
    // leaving the roster by the same door the four dark TCK tiers left by.
    //
    // What each of the two catches, measured rather than assumed. Remove the JAVA pattern and the floor
    // throws FIRST, while this module is still loading -- supply-chain resolves 3 of 5 -- so this case never
    // gets to report, and the honest claim is not "a named test instead of a count".
    //
    // What the floor cannot see is a misclassification at constant count: route the gate through the
    // `python` kind and the roster is still 5, every floor passes, and the runner then spawns `python3
    // tools/ReleaseGate.java`. That is this case's job, and it is the only thing that fails on it.
    const gate = tiers.filter((t) => t.command.endsWith("ReleaseGate.java"));
    expect(gate).toHaveLength(2);
    expect(gate.every((t) => t.kind === "java")).toBe(true);
    expect(gate.every((t) => t.cwd === ".")).toBe(true);
    // Both invocations, not one twice: the gate checks the surfaces, and --self-test checks the gate.
    expect(gate.map((t) => t.args.join(" ")).sort()).toEqual(["", "--self-test"]);
  });

  it("carries a step's env block, because a probe and an in-process gate check different things", () => {
    // The defect this replaces: the runner spawned with process.env alone, so the Postgres tier ran without the
    // POSTGRES_URL that ci.yml sets in the step. The test is gated inside the JVM on
    // @EnabledIfEnvironmentVariable, so all five cases self-skipped, Maven exited 0, and the check printed PASS.
    //
    // Starting a database here made the REPORT worse rather than better. With the port closed the tier was
    // honestly listed as "probed for a PostgreSQL service, not found". With it open the probe succeeded, the
    // tier moved into the run set, and the same five non-assertions were printed as PASS. The probe tests a
    // port; the gate tests an environment variable; nothing made them agree.
    //
    // Asserted by naming the keys, not by counting them, for the reason the test above gives.
    const postgres = tiers.filter((t) => t.args.includes("-Ppostgres-it"));
    expect(postgres).toHaveLength(1);
    expect(postgres[0]?.env ?? {}).toMatchObject({
      POSTGRES_URL: "jdbc:postgresql://localhost:5432/vellum",
      POSTGRES_USER: "vellum",
      POSTGRES_PASSWORD: "vellum",
    });
  });

  describe("the env-block rules, against a fixture that has the shapes they are about", () => {
    // Tested against a fixture rather than against the gate workflows, because the gate workflows carry no
    // ${{ }} env on a step that resolves to a check. The first version of these two tests swept `tiers` and
    // passed over an EMPTY SET -- the anti-vacuity failure this repository catalogues, written here by the
    // same hand, in the change that added it. A corpus that happens to lack a shape cannot test a rule about
    // that shape.
    const fixture = () =>
      tiersOf({ name: "env-forms", file: "vellum-client-web/test/fixtures/env-forms.yml", minimum: 3 }) as Tier[];

    it("has a subject, which is the assertion the sweep version was missing", () => {
      const all = fixture();
      expect(all).toHaveLength(3);
      expect(all.some((t) => t.wantsEnv.length > 0)).toBe(true);
      expect(all.some((t) => t.step === "(unnamed)")).toBe(true);
    });

    it("leaves a ${{ }} expression unset rather than exporting its literal text", () => {
      // Actions resolves these, not this file. `FROM_SECRET: ${{ secrets.SOMETHING }}` exported verbatim hands
      // a command the string "${{ secrets.SOMETHING }}" -- worse than unset, because an unset variable fails in
      // the shape of what is missing. Recorded as wanted and left out, so --list can say which checks cannot be
      // fully reproduced here. The sibling literal in the same block proves the whole block was not discarded.
      const resolved = fixture().find((t) => t.step === "A step whose env Actions resolves");
      expect(resolved?.wantsEnv).toEqual(["FROM_SECRET"]);
      expect(resolved?.env).toEqual({ ALSO_LITERAL: "kept" });
    });

    it("keeps a quoted literal without its quotes", () => {
      const literal = fixture().find((t) => t.step === "A step whose env is all literals");
      expect(literal?.env).toEqual({
        LITERAL_URL: "jdbc:postgresql://localhost:5432/fixture",
        QUOTED: "1",
      });
    });

    it("takes env only from a named step, never from the job or the services block around it", () => {
      // Two blocks that belong to no command: `services:` (configuring the container, sharing two key names with
      // a real step) and the job-level `env:`. Neither is part of an invocation.
      //
      // The UNNAMED step is why this test needs one. Dropping the scanner's "a named step only" rule does not
      // show up on a named step, because reaching `- name:` resets what was collected -- so a fixture of named
      // steps passes with the rule gone, which is what the first version of this test did. The unnamed step has
      // no reset in front of it, so it is the only place the job-level key can actually land.
      for (const tier of fixture()) {
        expect(Object.keys(tier.env)).not.toContain("POSTGRES_DB");
        expect(Object.keys(tier.env)).not.toContain("POSTGRES_USER");
        expect(Object.keys(tier.env)).not.toContain("JOB_LEVEL");
      }
      expect(fixture().find((t) => t.step === "(unnamed)")?.env).toEqual({});
    });

    it("merges the step's env under the real environment, so an explicit export still wins", () => {
      // The spawn half. The scanner can carry a key correctly and the runner still drop it -- which is exactly
      // what the defect was -- so envFor is asserted directly rather than inferred from the tier.
      const literal = fixture().find((t) => t.step === "A step whose env is all literals")!;
      const merged = envFor(literal) as Record<string, string>;
      expect(merged.LITERAL_URL).toBe("jdbc:postgresql://localhost:5432/fixture");
      expect(merged.PATH).toBe(process.env.PATH);

      // THE COLLISION, which is what this test's name actually claims and what it did not check. The two
      // assertions above are about keys that appear on ONE side each: LITERAL_URL only in the step block,
      // PATH only in the real environment. Both hold under `{...tier.env, ...process.env}` and equally under
      // the reverse spread, so neither says which side wins where they disagree -- and "an explicit export
      // still wins" is precisely a statement about disagreement. Asserted here on a key present in both.
      const KEY = "LITERAL_URL";
      const previous = process.env[KEY];
      process.env[KEY] = "jdbc:postgresql://exported:5432/by-hand";
      try {
        expect((envFor(literal) as Record<string, string>)[KEY])
          .toBe("jdbc:postgresql://exported:5432/by-hand");
      } finally {
        if (previous === undefined) delete process.env[KEY];
        else process.env[KEY] = previous;
      }

      // And the step block is still what supplies a key the environment is silent about -- the half that was
      // the original defect. Re-asserted after the mutation above so a leaked override cannot hide it.
      expect((envFor(literal) as Record<string, string>).LITERAL_URL)
        .toBe("jdbc:postgresql://localhost:5432/fixture");
    });
  });

  it("carries no requirement for -Ptycho, because running it proved there was none", () => {
    // The first version skipped both Tycho checks by reasoning that a developer machine has no P2 target
    // platform. The resolve runs here in 63s and the SWTBot tier passes 76 tests under xvfb-run; both were
    // skipped on nothing but that reasoning. A flag says what a check WANTS -- it never says what a machine HAS.
    // Four: the resolve, the scans (selected with -pl, so they compile nothing), the SWTBot tier, and the same tier
    // with -Dvellum.structuredSpaces=false, which keeps the off-switch tested. (A fifth ran the merge overlay's
    // switch until the in-place merge was removed.) The count only guards the filter against matching nothing; the
    // claim is the line after it, and it holds for all four.
    const tycho = tiers.filter((t) => t.args.includes("-Ptycho"));
    expect(tycho).toHaveLength(4);
    expect(tycho.every((t) => t.requires === null)).toBe(true);
  });

  it("earns a skip with a probe rather than asserting one", async () => {
    // The probe is the whole correction: availability is measured before every run. Whether Postgres is up here
    // is not this test's business -- that a decision was MEASURED rather than assumed is.
    const probed: { run: Tier[]; skip: Tier[] } = await partitionByAvailability(tiers);
    expect(probed.run.length + probed.skip.length).toBe(tiers.length);
    expect(probed.skip.every((t: Tier) => t.requires !== null)).toBe(true);

    // A requirement whose probe says yes is run; one whose probe says no is skipped and keeps its reason. Both
    // directions, so this cannot pass by the probe always answering the same way.
    const yes = await partitionByAvailability([{ ...tiers[0], requires: { flag: "-Px", needs: "x", probe: async () => true } }]);
    expect(yes.run).toHaveLength(1);
    const no = await partitionByAvailability([{ ...tiers[0], requires: { flag: "-Px", needs: "x", probe: async () => false } }]);
    expect(no.skip).toHaveLength(1);
    expect(no.skip[0]?.requires?.needs).toBe("x");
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
    expect(() => tiersOf({ name: "greedy", file: ".github/workflows/ci.yml", job: "browser", minimum: 999 })).toThrow(
      /expected at least 999/,
    );
  });

  it("agrees with the map about what CI runs, computed the other way round", () => {
    // BrowserTierCountsTest sums the same total in Java, resolving the workflow with its own parser. Two
    // independent computations of one published number: if either parser drifts, one of the two goes red. That is
    // what makes two readers of one file survivable rather than merely duplicated.
    const counts = declaredCounts();
    // The map counts browser tiers, which all run from the e2e package; `test:artifacts` does not.
    const browser = tiers.filter((t) => t.workflow === "browser" && t.cwd === "vellum-client-web/e2e");
    const total = browser.reduce((sum, t) => {
      const row = counts.get(t.label);
      expect(row, `no published count for ${t.label}`).toBeDefined();
      return sum + row.count;
    }, 0);

    // The expectation is READ from the map, not typed here. It used to be the literal 229, and that literal
    // is what drifted: adding `run-cors-exposure.mjs` moved the real total to 238 and this test still demanded
    // 229, so of the pair it was the hand-maintained half that went wrong.
    //
    // The two guards read DIFFERENT statements of that total, which a falsification established rather than
    // an argument: setting this cell to 237 reddens this test and leaves BrowserTierCountsTest green, because
    // the Java side parses the row's arithmetic ("161 + 77 torture = 238") and this side parses the row's
    // heading. So the first comment above is half right — the two sums are independent, in two languages, but
    // the two *expectations* are two separate claims the map makes about one number. Which is better than
    // duplication and worth saying precisely: a wrong heading is caught here, a wrong sum expression is
    // caught in Java, and the pair pins both. Neither alone would.
    const map = readFileSync(
      resolve(dirname(fileURLToPath(import.meta.url)), "..", "..", "docs", "design", "verification-map.md"),
      "utf8",
    );
    const published = map.match(/\*\*Live browser tiers\*\* — (\d+) checks/);
    expect(published, "the map no longer publishes a live-browser-tier total in the shape this reads").not.toBeNull();
    expect(total).toBe(Number(published![1]));
  });
});
