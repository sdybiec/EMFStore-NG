import { describe, expect, it } from "vitest";
import { WorkspaceDirectory } from "../src/workspace/directory.js";

/** A small library graph: shelf → [book1, book2]; book1 → author; author → book1 (a cycle). */
const PROJECT = {
  elements: [
    { id: "shelf", type: "Shelf", attributes: { name: { k: "s", v: "Fiction" } }, references: { books: ["book1", "book2"] } },
    { id: "book1", type: "Book", attributes: { title: { k: "s", v: "A" } }, references: { author: ["author"] } },
    { id: "book2", type: "Book", attributes: { title: { k: "s", v: "B" } }, references: {} },
    { id: "author", type: "Author", attributes: { name: { k: "s", v: "Ann" } }, references: { wrote: ["book1"] } },
  ],
};

describe("WorkspaceDirectory", () => {
  const dir = WorkspaceDirectory.of(PROJECT);

  it("lists all elements as { id, type }", () => {
    expect(dir.all()).toEqual([
      { id: "shelf", type: "Shelf" },
      { id: "book1", type: "Book" },
      { id: "book2", type: "Book" },
      { id: "author", type: "Author" },
    ]);
    expect(dir.has("book1")).toBe(true);
    expect(dir.has("nope")).toBe(false);
  });

  it("gives a node view with attributes, outgoing references, and incoming edges", () => {
    expect(dir.node("book1")).toEqual({
      id: "book1",
      type: "Book",
      attributes: { title: { k: "s", v: "A" } },
      references: { author: ["author"] },
      referencedBy: [
        { id: "shelf", feature: "books" },
        { id: "author", feature: "wrote" },
      ],
    });
    expect(dir.node("missing")).toBeNull();
  });

  it("flattens children across reference features (de-duplicated)", () => {
    expect(dir.children("shelf")).toEqual(["book1", "book2"]);
    expect(dir.children("book2")).toEqual([]);
  });

  it("roots are the elements nothing references", () => {
    expect(dir.roots()).toEqual(["shelf"]); // book1/book2/author all have incoming edges
  });

  it("expands a reference subtree, showing a cycle as a truncated leaf", () => {
    expect(dir.subtree("shelf")).toEqual({
      id: "shelf",
      type: "Shelf",
      children: [
        {
          id: "book1",
          type: "Book",
          children: [
            {
              id: "author",
              type: "Author",
              // author → book1, but book1 is on the path above → truncated leaf (no infinite recursion)
              children: [{ id: "book1", type: "Book", children: [], truncated: true }],
            },
          ],
        },
        { id: "book2", type: "Book", children: [] },
      ],
    });
    expect(dir.subtree("missing")).toBeNull();
  });

  it("skips a dangling reference in a subtree", () => {
    const d = WorkspaceDirectory.of({
      elements: [{ id: "a", type: "A", references: { r: ["ghost"] } }],
    });
    expect(d.subtree("a")).toEqual({ id: "a", type: "A", children: [] }); // "ghost" is not present → skipped
    expect(d.children("a")).toEqual(["ghost"]); // children still reports the raw edge
  });

  it("of() tolerates a missing/empty elements array", () => {
    expect(WorkspaceDirectory.of(null).all()).toEqual([]);
    expect(WorkspaceDirectory.of({}).all()).toEqual([]);
  });
});
