import { describe, expect, it } from "vitest";
import { MemoryVellumServer, openTestWorkspace, type TestWorkspace } from "../src/index.js";
import { addRef, engine, library, removeRef, setAttr } from "./support.js";

/**
 * `update(policy, { withChanges: true })` on the real engine: what an app that keeps a live model of its own reads
 * instead of the whole project after every update (ADR 0022 §11f). The property: an app that applies only the
 * reported changes to what it held before ends up holding exactly the workspace's project — over random edits by
 * another user, with this user's own edits pending through some of the merges.
 */

type Element = { id: string; type: string; attributes: Record<string, { v: string }>; references?: Record<string, string[]> };
type Project = { elements: Element[] };

function rng(seed: number) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** One random app edit over `project`, with ids that cannot collide between users. */
function edit(project: Project, random: () => number, tag: string, n: number): unknown[] {
  const items = project.elements.filter((e) => e.type === "Item");
  const pick = () => items[Math.floor(random() * items.length)]!;
  const roll = random();
  if (roll < 0.3 && items.length > 0) {
    const item = pick();
    return [setAttr(item.id, "title", `${tag}${n}`, item.attributes.title?.v ?? null)];
  }
  if (roll < 0.55 && items.length > 1) {
    const from = pick();
    const to = pick();
    if (from.id === to.id) return [];
    const tags = from.references?.tags ?? [];
    return tags.includes(to.id) ? [removeRef(from.id, "tags", to.id, tags.indexOf(to.id))] : [addRef(from.id, "tags", to.id, tags.length)];
  }
  if (roll < 0.8 || items.length <= 2) {
    const id = `${tag}-new-${n}`;
    const lib = project.elements.find((e) => e.type === "Library")!;
    return [
      { op: "createDelete", isDelete: false, elements: [{ id, type: "Item", attributes: { title: { k: "s", v: id } }, references: {}, maps: {}, featureMaps: {}, multiAttributes: {} }] },
      addRef(lib.id, "items", id, Math.floor(random() * ((lib.references?.items ?? []).length + 1))),
    ];
  }
  // A delete that leaves the references to its element for the client to remove at commit.
  const victim = pick();
  const lib = project.elements.find((e) => e.type === "Library")!;
  return [
    removeRef(lib.id, "items", victim.id, (lib.references?.items ?? []).indexOf(victim.id)),
    { op: "createDelete", isDelete: true, elements: [{ maps: {}, featureMaps: {}, multiAttributes: {}, references: {}, ...victim }] },
  ];
}

const byId = (p: Project) => new Map(p.elements.map((e) => [e.id, JSON.stringify(e)] as const));
function sameModel(a: Project, b: Project): string | null {
  const x = byId(a);
  const y = byId(b);
  for (const id of new Set([...x.keys(), ...y.keys()])) if (x.get(id) !== y.get(id)) return `${id}: mirror ${x.get(id) ?? "nothing"}, workspace ${y.get(id) ?? "nothing"}`;
  return null;
}

describe("update with changes, on the real engine", () => {
  for (const seed of [1, 2, 3, 4, 5, 6]) {
    it(`applying only the reported changes keeps a mirror equal to the workspace (seed ${seed})`, async () => {
      const random = rng(seed);
      const server = new MemoryVellumServer({ engine: engine() });
      server.seedProject("p", library());
      const other: TestWorkspace = await openTestWorkspace({ projectId: "p", server, engine: engine() });
      const me: TestWorkspace = await openTestWorkspace({ projectId: "p", server, engine: engine() });
      let mirror = (await me.facade.project()) as Project;
      let updates = 0;
      let named = 0;
      for (let n = 0; n < 40; n++) {
        const theirs = edit((await other.facade.project()) as Project, random, "o", n);
        if (theirs.length > 0) {
          await other.facade.edit(theirs);
          await other.facade.commitWithRebase("theirs", "PreferLocal");
        }
        if (random() < 0.4) {
          const mine = edit((await me.facade.project()) as Project, random, "m", n);
          if (mine.length > 0) {
            await me.facade.edit(mine);
            mirror = (await me.facade.project()) as Project; // the app made these edits itself, so it holds them
          }
        }
        const out = await me.facade.update("PreferLocal", { withChanges: true });
        expect(out.changes, "asked for, so given").toBeDefined();
        const changed = new Map((out.changes!.elements as Element[]).map((e) => [e.id, e] as const));
        const absent = new Set(out.changes!.absent);
        mirror = {
          elements: [
            ...mirror.elements.filter((e) => !changed.has(e.id) && !absent.has(e.id)),
            ...changed.values(),
          ],
        };
        named += changed.size + absent.size;
        if (out.status !== "UP_TO_DATE") updates++;
        expect(sameModel(mirror, (await me.facade.project()) as Project), `after update ${n}`).toBeNull();
        if (random() < 0.5 && (await me.facade.hasPending())) {
          await me.facade.commitWithRebase("mine", "PreferLocal");
          mirror = (await me.facade.project()) as Project;
        }
      }
      expect(updates).toBeGreaterThan(20);
      // Changes, not the project: far fewer elements named than an update count times the model's size.
      expect(named).toBeLessThan(updates * mirror.elements.length);
    });
  }
});
