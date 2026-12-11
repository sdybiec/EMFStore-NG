import { describe, expect, it } from "vitest";
import {
  expectConvergence,
  openTestWorkspace,
  runConvergence,
  structuralProblems,
  type ConvergenceEditContext,
  type ConvergenceStep,
} from "../src/index.js";
import { LIBRARY_SCHEMA, addRef, engine, library, removeRef, setAttr } from "./support.js";

/**
 * The convergence harness on the real engine, with an app that does what apps do to a model with references in it:
 * retitle an item, tag one item with another, and delete an item. The stand-in engine cannot run this — it does not
 * reconcile references — and it is exactly where a multi-user app goes wrong.
 */

interface Element {
  id: string;
  type: string;
  attributes: Record<string, { k: string; v: string }>;
  references?: Record<string, string[]>;
}

/**
 * The library app. `scrub` is the difference between a correct delete and the one a first version of an app writes:
 * before deleting an item, remove every reference to it that this user can see.
 */
const libraryApp = (scrub: boolean) => ({ project, random, pick, user }: ConvergenceEditContext) => {
  const elements = (project as { elements: Element[] }).elements;
  const items = elements.filter((e) => e.type === "Item");
  const roll = random();
  if (roll < 0.4) {
    const item = pick(items)!;
    return [setAttr(item.id, "title", `u${user}-${Math.floor(random() * 1000)}`, item.attributes.title!.v)];
  }
  if (roll < 0.8) {
    const from = pick(items)!;
    const to = pick(items)!;
    if (from.id === to.id) return [];
    const tags = from.references?.tags ?? [];
    return tags.includes(to.id) ? [removeRef(from.id, "tags", to.id, tags.indexOf(to.id))] : [addRef(from.id, "tags", to.id, tags.length)];
  }
  if (items.length <= 2) return [];
  const victim = pick(items)!;
  const ops: unknown[] = [];
  if (scrub) {
    for (const element of elements) {
      if (element.id === victim.id) continue;
      for (const [feature, targets] of Object.entries(element.references ?? {})) {
        const index = targets.indexOf(victim.id);
        if (index >= 0) ops.push(removeRef(element.id, feature, victim.id, index));
      }
    }
  }
  ops.push({ op: "createDelete", isDelete: true, elements: [{ maps: {}, featureMaps: {}, multiAttributes: {}, references: {}, ...victim }] });
  return ops;
};

const RULES = { singleValued: ["mentor"] };

/** A library of eight items: with the three `library()` has, two deletes leave nothing more to delete. */
function shelves(): ReturnType<typeof library> {
  const seed = library();
  const lib = seed.elements[0] as unknown as Element;
  for (let i = 3; i < 8; i++) {
    seed.elements.push({ id: `i${i}`, type: "Item", attributes: { title: { k: "s", v: `item ${i}` } }, references: {} } as never);
    lib.references!.items!.push(`i${i}`);
  }
  return seed;
}

describe("a convergence run on the real engine", () => {
  it("converges an app that retitles, tags and deletes, with every version sound by the server's own rules", async () => {
    const runs = await expectConvergence({
      seeds: [1, 2, 3, 4, 5, 6],
      initial: shelves(),
      edit: libraryApp(true),
      engine: engine(),
      schema: LIBRARY_SCHEMA,
      rules: RULES,
    });
    expect(runs.map((r) => r.problems)).toEqual(runs.map(() => []));
    // It has to have met the cases the merge exists for, or passing means nothing.
    expect(Math.min(...runs.map((r) => r.versions))).toBeGreaterThanOrEqual(3);
  }, 120_000);

  it("finds the delete that leaves references behind, and shrinks it to the one edit", async () => {
    const options = { initial: shelves(), edit: libraryApp(false), engine: engine(), schema: LIBRARY_SCHEMA, rules: RULES };
    const failure = await expectConvergence({ ...options, seeds: [1, 2, 3, 4, 5, 6] }).then(() => null, (e: Error) => e.message);
    // Both checks say it: the structural one in the soaks' words, the server's validator in its own.
    expect(failure).toMatch(/^seed 1 did not converge \(\d+ steps, \d+ versions\):\n  - version v\d+, committed by user-\d, is not well-formed: lib references absent i\d; \[dangling-reference\] lib\.items/);
    expect(failure).toMatch(/the smallest plan that still fails has 1 step\(s\)/);
    const pasted = /rerun it with \{ seed: (\d+), steps: (\[.*\]) \}/.exec(failure!)!;
    const steps = JSON.parse(pasted[2]!) as ConvergenceStep[];
    expect(steps.map((step) => step.kind)).toEqual(["edit"]);
    const rerun = await runConvergence({ ...options, seed: Number(pasted[1]), steps });
    expect(rerun.problems).toHaveLength(1);
    expect(rerun.problems[0]).toMatch(/^version v2, committed by user-\d, is not well-formed: lib references absent i\d/);
  }, 120_000);

  it("reports a sync the server refuses, with the server's reason: an app that writes a derived feature", async () => {
    // `count` is declared on Library and not stored. A governed server refuses a write to it whatever its policy.
    const run = await runConvergence({
      seed: 1,
      initial: shelves(),
      engine: engine(),
      schema: LIBRARY_SCHEMA,
      edit: () => [setAttr("lib", "count", "8")],
    });
    expect(run.problems).toHaveLength(1);
    expect(run.problems[0]).toMatch(/^step \d+ of \d+: user-\d's sync was refused: .*count/);
    expect(run.versions).toBe(0);
  });

  it("reports an edit the engine will not record, with the operations the app produced", async () => {
    const run = await runConvergence({ seed: 1, initial: shelves(), engine: engine(), edit: () => [{ op: "retitle", item: "i0" }] });
    expect(run.problems).toHaveLength(1);
    expect(run.problems[0]).toMatch(/^step 1 of \d+: user-\d's edit was not accepted: .* — the operations were \[\{"op":"retitle","item":"i0"\}\]$/);
  });

  it("needs many runs to find it, because a merge repairs that delete and a plain commit does not", async () => {
    // The same careless delete, committed two ways. This is why a scripted test of "delete an item" passes or fails
    // by accident of what else was going on, and why the run above did not report the first delete it made.
    const careless = async (someoneElseCommitsFirst: boolean) => {
      const ws = await openTestWorkspace({ engine: engine(), initial: shelves() });
      const i5 = ((await ws.facade.project()) as { elements: Element[] }).elements.find((e) => e.id === "i5")!;
      await ws.facade.edit([{ op: "createDelete", isDelete: true, elements: [{ maps: {}, featureMaps: {}, multiAttributes: {}, references: {}, ...i5 }] }]);
      if (someoneElseCommitsFirst) ws.server.commitAs(ws.projectId, [setAttr("i0", "title", "theirs", "zero")]);
      await ws.facade.commitWithRebase("delete i5");
      return structuralProblems(ws.server.state(ws.projectId));
    };
    expect(await careless(false)).toEqual(["lib references absent i5"]);
    expect(await careless(true)).toEqual([]);
  });
});
