import { describe, expect, it } from "vitest";
import {
  edit,
  expectConvergence,
  planConvergence,
  project,
  runConvergence,
  shrinkConvergence,
  type ConvergenceEditContext,
  type TestProject,
} from "../src/index.js";

/**
 * The convergence harness on the stand-in engine: what it plans, that it is reproducible, and — since a harness every
 * app passes proves nothing — that an app with a bug in its edits is told so, with a plan small enough to read.
 */

const SEED_PROJECT = () =>
  project({ book: { title: "orig", pages: "100" }, shelf: { label: "A" }, desk: { owner: "nobody" } });

/** A sound app: it edits one attribute of one element, anchored on what the user sees. */
const soundApp = ({ project: seen, pick, random, user }: ConvergenceEditContext) => {
  const element = pick((seen as TestProject).elements)!;
  const feature = pick(Object.keys(element.attributes))!;
  return [edit(seen, element.id, feature, `u${user}-${Math.floor(random() * 1000)}`)];
};

/** The same app with one bad action in five: it points an element at something that was never created. */
const appThatPointsAtNothing = (context: ConvergenceEditContext) =>
  context.random() < 0.2
    ? [{ op: "singleRef", element: "book", feature: "shelvedOn", bidirectional: false, opposite: null, oldValue: null, newValue: "ghost" }]
    : soundApp(context);

describe("a convergence run", () => {
  it("converges a sound app over many seeds, and really ran: edits, versions, reloads, offline users", async () => {
    const runs = await expectConvergence({ seeds: [1, 2, 3, 4, 5, 6, 7, 8], initial: SEED_PROJECT(), edit: soundApp });
    expect(runs.map((r) => r.problems)).toEqual(runs.map(() => []));
    for (const run of runs) {
      expect(run.operations, `seed ${run.seed}`).toBeGreaterThanOrEqual(18); // 6 rounds x 3 users x at least 1 edit
      expect(run.versions, `seed ${run.seed}`).toBeGreaterThanOrEqual(3);
    }
    const kinds = new Set(runs.flatMap((r) => r.steps.map((s) => s.kind)));
    expect([...kinds].sort()).toEqual(["edit", "reload", "sync"]);
    // Somebody stayed offline through a round in which somebody else synced: that is the divergence being tested.
    const stayedOffline = runs.some((run) => {
      const syncs = run.steps.filter((s) => s.kind === "sync").length;
      return syncs > 0 && syncs < 6 * 3;
    });
    expect(stayedOffline).toBe(true);
  });

  it("plans the same steps for the same seed, and different ones for another", () => {
    const options = { initial: SEED_PROJECT(), edit: soundApp };
    expect(planConvergence({ ...options, seed: 7 })).toEqual(planConvergence({ ...options, seed: 7 }));
    expect(planConvergence({ ...options, seed: 7 })).not.toEqual(planConvergence({ ...options, seed: 8 }));
    expect(planConvergence({ ...options, seed: 7, users: 5, rounds: 2 }).every((s) => s.user < 5)).toBe(true);
  });

  it("reproduces: the same seed finds the same problems at the same steps", async () => {
    const options = { seed: 3, initial: SEED_PROJECT(), edit: appThatPointsAtNothing };
    const first = await runConvergence(options);
    const second = await runConvergence(options);
    expect(first.problems.length).toBeGreaterThan(0);
    expect(second).toEqual(first);
  });

  it("tells an app that points at nothing which version broke, and by whom", async () => {
    const run = await runConvergence({ seed: 3, initial: SEED_PROJECT(), edit: appThatPointsAtNothing });
    expect(run.problems).toHaveLength(1);
    expect(run.problems[0]).toMatch(/^version v\d+, committed by user-\d, is not well-formed: book references absent ghost$/);
  });

  it("shrinks that failure to the one edit that caused it", async () => {
    const options = { seed: 3, initial: SEED_PROJECT(), edit: appThatPointsAtNothing };
    const full = await runConvergence(options);
    const smallest = await shrinkConvergence(options, full.steps);
    expect(full.steps.length).toBeGreaterThan(20);
    // One step, not two: every run ends by draining, so the sync that carried the edit to the server is not needed.
    expect(smallest.map((s) => s.kind)).toEqual(["edit"]);
    // The smallest plan fails by itself, and shrinking is deterministic.
    expect((await runConvergence({ ...options, steps: smallest })).problems).toHaveLength(1);
    expect(await shrinkConvergence(options, full.steps)).toEqual(smallest);
  });

  it("fails an expectation with the seed, the problem, and a plan to paste back", async () => {
    const failure = await expectConvergence({ seeds: [1, 2, 3], initial: SEED_PROJECT(), edit: appThatPointsAtNothing })
      .then(() => null, (error: Error) => error.message);
    expect(failure).toMatch(/^seed \d did not converge \(\d+ steps, \d+ versions\):/);
    expect(failure).toMatch(/book references absent ghost/);
    expect(failure).toMatch(/the smallest plan that still fails has 1 step\(s\)/);
    const pasted = /rerun it with \{ seed: (\d+), steps: (\[.*\]) \}/.exec(failure!)!;
    const rerun = await runConvergence({
      seed: Number(pasted[1]),
      steps: JSON.parse(pasted[2]!),
      initial: SEED_PROJECT(),
      edit: appThatPointsAtNothing,
    });
    expect(rerun.problems[0]).toMatch(/book references absent ghost/);
  });

  it("says a policy that asks the user cannot be run, instead of hanging on the question", async () => {
    // Everyone rewrites the one title, so the first stale sync meets a hard conflict.
    const run = await runConvergence({
      seed: 1,
      initial: SEED_PROJECT(),
      policy: "AbortOnHardConflict",
      edit: ({ project: seen, user, random }) => [edit(seen, "book", "title", `u${user}-${random()}`)],
    });
    expect(run.problems[0]).toMatch(/user-\d's merge stopped on a conflict \(ABORTED\) — the run cannot answer one/);
  });

  it("stops at an edit function that throws, naming the step and the user", async () => {
    const boom = () => {
      throw new Error("no element selected");
    };
    await expect(runConvergence({ seed: 1, initial: SEED_PROJECT(), edit: boom })).rejects.toThrow(
      /^step 1 of \d+: the edit function threw for user-\d: no element selected$/,
    );
  });

  it("treats an edit function with nothing to do as nothing, not as a problem", async () => {
    const run = await runConvergence({ seed: 1, initial: SEED_PROJECT(), edit: () => [] });
    expect(run).toMatchObject({ problems: [], versions: 0, operations: 0 });
  });
});
