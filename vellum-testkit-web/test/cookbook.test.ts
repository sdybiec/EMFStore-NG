import { describe, expect, it } from "vitest";
import { testOfflineEditing } from "../cookbook/cookbook.js";

/**
 * Drives the testkit cookbook recipe so it cannot rot unnoticed. The doc-drift half of the guard lives in
 * `vellum-client-web/test/cookbook.test.ts`; this file proves the recipe still *works* — which for this recipe means
 * something slightly unusual: the recipe is itself a test, so running it here is running the thing it teaches.
 */
describe("cookbook recipe 8 · test an offline feature without a server", () => {
  it("rebases onto another client's commit and recovers uncommitted work across a reload", async () => {
    expect(await testOfflineEditing()).toEqual({
      phase: "commit",
      title: "my title",
      pages: "200",
      stillPending: false,
      recovered: "not yet pushed",
    });
  });
});
