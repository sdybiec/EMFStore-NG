import { describe, expect, it } from "vitest";

/**
 * **`versionWord` — the one version match every SPA tier reads a page through.**
 *
 * Each SPA tier once wrote its own version match, and each left a different side open: the two-client tier matched
 * substrings (`v1` inside "base v11"), the server-UI tier left "base" unbounded on the left ("database v1" passed for
 * v1), and the conflict tier's wait had no bound after the version. The conflict tier found the defect class for real,
 * with Vue's editor heading reading "base v01 pending", a version run into the next word. The helper now lives in
 * `e2e/spa-apps.mjs` and every tier uses it, so a regression in it reaches all of them at once while each still
 * passes. This file is what notices: the browser tiers cannot, because the apps render well-formed headings today.
 *
 * <p>The cases are the shapes the three apps actually render (React puts the pending badge in its own span, so the
 * heading text reads "base v1 1 pending") and the near-misses each tier once accepted.
 */
// @ts-expect-error — untyped .mjs, like the harness imports beside it; the directive covers the line that follows it.
const spaApps = () => import("../e2e/spa-apps.mjs");

async function versionWord(version: unknown, prefix?: string): Promise<RegExp> {
  const mod = await spaApps();
  return mod.versionWord(version, prefix);
}

describe("versionWord", () => {
  it("accepts the version where each app renders it", async () => {
    const base = await versionWord("v1", "base");
    for (const heading of [
      "base v1",
      "Offline editor · base v1",
      "Offline editor · base v1 1 pending", // React: the badge's leading space
      "Offline editor · base v1 · 1 pending",
      "base  v1", // more than one space
      "base v1)",
    ]) {
      expect(base.test(heading), heading).toBe(true);
    }
    expect((await versionWord("v3", "latest")).test("latest v3 by e2e")).toBe(true);
    expect((await versionWord("v3")).test("Head v3")).toBe(true);
  });

  it("rejects a longer version: the bound after it", async () => {
    expect((await versionWord("v1", "base")).test("base v11")).toBe(false);
    expect((await versionWord("v0", "base")).test("base v01 pending")).toBe(false); // the Vue heading the conflict tier found
    expect((await versionWord("v1", "latest")).test("latest v10")).toBe(false);
    expect((await versionWord("v1")).test("Head v12")).toBe(false);
  });

  it("rejects a longer prefix word: the bound before it", async () => {
    const base = await versionWord("v1", "base");
    expect(base.test("database v1")).toBe(false);
    expect(base.test("rebase v1")).toBe(false);
  });

  it("rejects a version run into the word before it, with or without a prefix", async () => {
    expect((await versionWord("v1")).test("Headv1")).toBe(false);
    expect((await versionWord("v1", "base")).test("basev1")).toBe(false);
  });

  it("matches the version and the prefix literally, not as patterns", async () => {
    expect((await versionWord("v1.2", "base")).test("base v1x2")).toBe(false);
    expect((await versionWord("v1.2", "base")).test("base v1.2")).toBe(true);
    expect((await versionWord("v1", "b.se")).test("base v1")).toBe(false);
  });

  it("matches nothing for a version that is not a string, rather than throwing or matching its text", async () => {
    // A scenario that failed before reading a head passes `undefined`. Interpolated, that became the text "undefined".
    for (const missing of [undefined, null, 1]) {
      const re = await versionWord(missing, "base");
      expect(re.test(`base ${String(missing)}`), String(missing)).toBe(false);
      expect(re.test(""), String(missing)).toBe(false);
    }
  });
});
