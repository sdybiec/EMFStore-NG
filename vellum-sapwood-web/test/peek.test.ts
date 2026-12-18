import { describe, expect, it } from "vitest";
import { find, librarian, metamodel, seedProject, server } from "./support.js";

/**
 * `VellumRecorder.peek` shows the operations recorded since the last `take` without forgetting them, so an app can
 * show what edits not yet handed to the workspace touched; `record` still hands every one of them over.
 */
describe("VellumRecorder.peek", () => {
  it("shows what is recorded and not yet taken, and leaves it to be taken", async () => {
    const pkg = await metamodel();
    const { ws, binding } = await librarian(pkg, server(seedProject(pkg)));
    expect(binding.recorder.peek()).toEqual([]);

    const item = find(binding, "i0");
    item.eSet(item.eClass().getEStructuralFeature("title")!, "Peeked");
    const seen = binding.recorder.peek();
    expect(seen).toEqual([expect.objectContaining({ op: "attribute", element: "i0", feature: "title" })]);
    (seen as unknown[]).length = 0; // a copy: emptying it changes nothing
    expect(binding.recorder.peek()).toHaveLength(1);
    expect(await ws.facade.hasPending()).toBe(false);

    const recorded = await binding.record();
    expect(recorded).toEqual([expect.objectContaining({ op: "attribute", element: "i0", feature: "title" })]);
    expect(binding.recorder.peek()).toEqual([]);
    expect(await ws.facade.hasPending()).toBe(true);
  });
});
