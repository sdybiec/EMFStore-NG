import { describe, expect, it } from "vitest";
import {
  expectConvergence,
  openTestWorkspace,
  runConvergence,
  structuralProblems,
  type ConvergenceEditContext,
  type ConvergenceStep,
} from "../src/index.js";
import { LIBRARY_SCHEMA, addRef, engine, library, removeRef, setAttr, setRef } from "./support.js";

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

  it("takes a reload that lists the same elements in another order as unchanged: element order is not the model", async () => {
    // Two users each create an item at the same place; after the second merges and commits, a reload lists the two new
    // elements the other way round, element for element identical. Vellum holds element order as not semantic
    // (ProjectDigest: "Elements are an identity set"), so the run must not call the workspace changed. Found by
    // ADR 0022's write-back gate, as a reload the harness reported changed.
    const create = ({ user }: ConvergenceEditContext) => [
      { op: "createDelete", isDelete: false, elements: [{ id: `n${user}`, type: "Item", attributes: { title: { k: "s", v: "new" } }, references: {}, maps: {}, featureMaps: {}, multiAttributes: {} }] },
      addRef("lib", "items", `n${user}`, 3),
    ];
    const steps: ConvergenceStep[] = [
      { kind: "edit", user: 0, salt: 1 }, { kind: "sync", user: 0 },
      { kind: "edit", user: 1, salt: 2 }, { kind: "sync", user: 1 },
      { kind: "reload", user: 1 },
    ];
    const run = await runConvergence({ seed: 1, steps, initial: library(), edit: create, engine: engine(), users: 2 });
    expect(run.problems).toEqual([]);
    expect(run.versions).toBe(2);
  });

  it("converges an app whose delete leaves references behind: the client removes them at commit", async () => {
    // This app broke head until 2026-12-11: seed 1 committed a delete from an up-to-date workspace and `lib.items`
    // went on naming the item. The host now asks the engine to remove such references before every commit.
    const runs = await expectConvergence({
      seeds: [1, 2, 3, 4, 5, 6],
      initial: shelves(),
      edit: libraryApp(false),
      engine: engine(),
      schema: LIBRARY_SCHEMA,
      rules: RULES,
    });
    expect(runs.map((r) => r.problems)).toEqual(runs.map(() => []));
  }, 120_000);

  it("finds the app that sets one end of a two-way reference, and shrinks it to the one edit", async () => {
    // `mentor` and `mentees` are opposites. An app that writes only `mentor` leaves half a pair, which no client
    // step repairs: the engine cannot know the other end unless the operation names it and the app writes both.
    const halfPairs = (context: ConvergenceEditContext) => {
      const items = (context.project as { elements: Element[] }).elements.filter((e) => e.type === "Item");
      const [from, to] = [context.pick(items)!, context.pick(items)!];
      if (context.random() < 0.7 || from.id === to.id || from.references?.mentor?.length) return libraryApp(true)(context);
      return [setRef(from.id, "mentor", to.id)];
    };
    const options = { initial: shelves(), edit: halfPairs, engine: engine(), schema: LIBRARY_SCHEMA, rules: RULES };
    const failure = await expectConvergence({ ...options, seeds: [1, 2, 3, 4, 5, 6] }).then(() => null, (e: Error) => e.message);
    expect(failure).toMatch(/^seed \d did not converge \(\d+ steps, \d+ versions\):\n  - version v\d+, committed by user-\d, is not well-formed: \[[a-z-]+\] i\d\.mentor/);
    expect(failure).toMatch(/the smallest plan that still fails has 1 step\(s\)/);
    const pasted = /rerun it with \{ seed: (\d+), steps: (\[.*\]) \}/.exec(failure!)!;
    const steps = JSON.parse(pasted[2]!) as ConvergenceStep[];
    expect(steps.map((step) => step.kind)).toEqual(["edit"]);
    const rerun = await runConvergence({ ...options, seed: Number(pasted[1]), steps });
    expect(rerun.problems).toHaveLength(1);
    expect(rerun.problems[0]).toMatch(/^version v2, committed by user-\d, is not well-formed: \[[a-z-]+\] i\d\.mentor/);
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

  it("commits a careless delete clean whether or not a merge came first, where the stand-in engine cannot", async () => {
    // The same delete, written without removing the references to the item, committed two ways. Before the client
    // scrubbed at commit these differed — a merge repaired it and a plain commit did not — so a scripted test of
    // "delete an item" passed or failed by accident of what else was going on.
    const careless = async (real: boolean, someoneElseCommitsFirst: boolean) => {
      const ws = await openTestWorkspace(real ? { engine: engine(), initial: shelves() } : { initial: shelves() });
      const i5 = ((await ws.facade.project()) as { elements: Element[] }).elements.find((e) => e.id === "i5")!;
      await ws.facade.edit([{ op: "createDelete", isDelete: true, elements: [{ maps: {}, featureMaps: {}, multiAttributes: {}, references: {}, ...i5 }] }]);
      if (someoneElseCommitsFirst) ws.server.commitAs(ws.projectId, [setAttr("i0", "title", "theirs", "zero")]);
      await ws.facade.commitWithRebase("delete i5");
      const head = ws.server.state(ws.projectId);
      // What the workspace holds is what the server holds: the removal was recorded, not only sent.
      expect(JSON.stringify(await ws.facade.project())).toBe(JSON.stringify(head));
      expect(await ws.facade.hasPending()).toBe(false);
      return structuralProblems(head);
    };
    expect(await careless(true, false)).toEqual([]);
    expect(await careless(true, true)).toEqual([]);
    // The stand-in engine has no such step, and says so by leaving the reference: it reconciles attribute edits only.
    expect(await careless(false, false)).toEqual(["lib references absent i5"]);
  });

  it("removes only what its own batch orphaned: a reference that was already dangling is not this commit's", async () => {
    // i0 cites `lost`, which this model never had. Deleting i5 carelessly removes the references to i5 and no others:
    // the commit resolves what it caused, and does not go looking for what it did not.
    const seed = shelves();
    (seed.elements.find((e) => e.id === "i0") as unknown as Element).references = { tags: ["lost"] };
    const ws = await openTestWorkspace({ engine: engine(), initial: seed });
    const i5 = ((await ws.facade.project()) as { elements: Element[] }).elements.find((e) => e.id === "i5")!;
    await ws.facade.edit([{ op: "createDelete", isDelete: true, elements: [{ maps: {}, featureMaps: {}, multiAttributes: {}, references: {}, ...i5 }] }]);
    await ws.facade.commitWithRebase("delete i5");
    expect(structuralProblems(ws.server.state(ws.projectId))).toEqual(["i0 references absent lost"]);
  });

  it("leaves the references to an element deleted and created again in one batch: it is there", async () => {
    // Cut and paste inside one commit. The batch deletes i5, so i5 is on the list of what it deleted; it also
    // creates it again, so nothing names a missing element and nothing may be removed.
    const ws = await openTestWorkspace({ engine: engine(), initial: shelves() });
    const i5 = ((await ws.facade.project()) as { elements: Element[] }).elements.find((e) => e.id === "i5")!;
    const snapshot = { maps: {}, featureMaps: {}, multiAttributes: {}, references: {}, ...i5 };
    await ws.facade.edit([{ op: "createDelete", isDelete: true, elements: [snapshot] }]);
    await ws.facade.edit([{ op: "createDelete", isDelete: false, elements: [snapshot] }]);
    await ws.facade.commitWithRebase("cut and paste i5");
    const head = ws.server.state(ws.projectId) as unknown as { elements: Element[] };
    expect(head.elements.find((e) => e.id === "lib")!.references!.items).toContain("i5");
    expect(structuralProblems(head)).toEqual([]);
  });

  it("keeps the removal through a reload between the delete and the commit, and after it", async () => {
    const ws = await openTestWorkspace({ engine: engine(), initial: shelves() });
    await ws.facade.edit([addRef("i0", "tags", "i5", 0)]);
    await ws.facade.commitWithRebase("tag i5");
    const i5 = ((await ws.facade.project()) as { elements: Element[] }).elements.find((e) => e.id === "i5")!;
    await ws.facade.edit([{ op: "createDelete", isDelete: true, elements: [{ maps: {}, featureMaps: {}, multiAttributes: {}, references: {}, ...i5 }] }]);
    const reloaded = await ws.reopen(); // the delete is pending; nothing has scrubbed yet
    await reloaded.facade.commitWithRebase("delete i5");
    expect(structuralProblems(reloaded.server.state(reloaded.projectId))).toEqual([]); // lib.items and i0.tags both
    const again = await reloaded.reopen(); // the base is rebuilt from the journal entry the commit wrote
    expect(JSON.stringify(await again.facade.project())).toBe(JSON.stringify(again.server.state(again.projectId)));
    expect(structuralProblems(await again.facade.project())).toEqual([]);
  });
});
