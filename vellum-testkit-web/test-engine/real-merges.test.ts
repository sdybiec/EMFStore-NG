import { describe, expect, it } from "vitest";
import { MemoryVellumServer, expectWellFormed, openTestWorkspace, structuralProblems } from "../src/index.js";
import { addRef, deleteItem, engine, library, setAttr, setRef } from "./support.js";

/**
 * A testkit workspace on the **real** engine merges the way the product does. Each scenario here is one the stand-in
 * engine gets wrong or cannot express, which is the point of offering the real one: an app's test that passes on the
 * stand-in says nothing about how its edits merge.
 */
describe("a testkit workspace on the real engine", () => {
  const normalise = (p: unknown) => JSON.stringify((p as { elements: Array<{ id: string }> }).elements.slice().sort((a, b) => a.id.localeCompare(b.id)));

  it("reconciles a reference to an element someone else deleted, where the stand-in leaves it dangling", async () => {
    // `loose` is in no list, so the only edge to it is the one this test makes: the stand-in applies a single
    // reference and a delete, which is all the contrast needs.
    const withLoose = () => {
      const seed = library();
      seed.elements.push({ id: "loose", type: "Item", attributes: { title: { k: "s", v: "loose" } }, references: {} });
      return seed;
    };
    const scenario = async (real: boolean) => {
      const ws = await openTestWorkspace(real ? { engine: engine(), initial: withLoose() } : { initial: withLoose() });
      await ws.facade.edit([setRef("i0", "mentor", "loose")]);
      ws.server.commitAs(ws.projectId, [deleteItem("loose", "loose")]);
      await ws.facade.commitWithRebase("point at loose");
      return { head: ws.server.state(ws.projectId), mine: await ws.facade.project() };
    };

    const real = await scenario(true);
    expectWellFormed(real.head, { what: "head" });
    expectWellFormed(real.mine, { what: "the workspace" });
    expect(normalise(real.mine)).toBe(normalise(real.head));

    // The contrast this suite exists for: the stand-in does not reconcile references, so the same app code leaves
    // its workspace and head naming a deleted element — and an app test on the stand-in would never know.
    const standIn = await scenario(false);
    expect(structuralProblems(standIn.mine)).toEqual(["i0 references absent loose"]);
    expect(structuralProblems(standIn.head)).toEqual(["i0 references absent loose"]);
  });

  it("applies list edits on the server, so two users' adds both reach head and every replica", async () => {
    const server = new MemoryVellumServer({ engine: engine() });
    server.seedProject("proj", library());
    const ada = await openTestWorkspace({ engine: engine(), server });
    const bob = await openTestWorkspace({ engine: engine(), server });
    await ada.facade.edit([addRef("i0", "tags", "i1")]);
    await bob.facade.edit([addRef("i0", "tags", "i2")]);
    await ada.facade.commitWithRebase("ada");
    await bob.facade.commitWithRebase("bob");
    await ada.facade.update();

    const head = server.state("proj") as { elements: Array<{ id: string; references?: Record<string, string[]> }> };
    expect(head.elements.find((e) => e.id === "i0")!.references!.tags!.slice().sort()).toEqual(["i1", "i2"]);
    expect(normalise(await ada.facade.project())).toBe(normalise(head));
    expect(normalise(await bob.facade.project())).toBe(normalise(head));
    expectWellFormed(head, { what: "head" });
  });

  it("survives a reload after a merge: the base is rebuilt through the real engine", async () => {
    const ws = await openTestWorkspace({ engine: engine(), initial: library() });
    await ws.facade.edit([setAttr("i0", "title", "mine", "zero")]);
    ws.server.commitAs(ws.projectId, [setAttr("i1", "title", "theirs", "one")]);
    await ws.facade.update();
    const before = await ws.facade.project();
    const reloaded = await ws.reopen();
    expect(await reloaded.facade.project()).toEqual(before);
    expect(await reloaded.facade.hasPending()).toBe(true);
  });

  it("refuses a workspace on the real engine over a server without it", async () => {
    const server = new MemoryVellumServer();
    server.seedProject("proj", library());
    await expect(openTestWorkspace({ engine: engine(), server })).rejects.toThrow(/apply the same commit differently/);
  });
});
