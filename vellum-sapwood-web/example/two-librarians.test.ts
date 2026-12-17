import { expect, it } from "vitest";
import { SCHEMA, emptyResource, engine, metamodel, seedProject } from "../test/support.js";
import { twoLibrarians } from "./two-librarians.js";

it("runs the two-librarians example", async () => {
  const pkg = await metamodel();
  const story = await twoLibrarians({ pkg, engine: engine(), schema: SCHEMA, newResource: () => emptyResource(pkg), seed: seedProject(pkg) });
  console.log(story.join("\n"));
  expect(story[0]).toBe('Ana adds "Dune": update UP_TO_DATE, commit COMMITTED');
  // Bob's offline retitle meets Ana's: under PreferLocal his own value is kept, and both converge on it.
  expect(story[2]).toBe('Bob retitles it "Neuromancer" offline, then syncs: update MERGED, commit COMMITTED');
  expect(story[3]).toBe('Bob\'s library now has 4 items, "Dune" among them: true');
  expect(story[4]).toBe('Both read the first item as "Neuromancer" and "Neuromancer"');
});
