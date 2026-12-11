import { describe, expect, it } from "vitest";
import { sep } from "node:path";
// @ts-expect-error -- untyped .mjs helper, as in freshness.test.ts
import { serverDistSourceDirs } from "../../vellum-engine-mergecore/parity/freshness.mjs";

/**
 * **Moved here from `freshness.test.ts` because it reads the built server dist**, which only a job that builds the
 * dist can supply. `web-ci` is a Node-only gate and builds no Java, so it runs `test:no-dist`, which excludes this
 * file by name; `browser-e2e` runs it as `test:server-dist` straight after its "Build the server dist" step.
 * `freshness.test.ts` checks that both halves of that arrangement are still in the workflows.
 *
 * Do not make this file skip when the dist is absent: an empty result is the case it exists to catch.
 */
describe("serverDistSourceDirs, against this checkout", () => {
  /**
   * **A population floor, and the reason it is the important assertion in this file.** Every test above would
   * pass with `moduleOfJar` returning the filename unchanged: the mapping would then match no directory, the
   * filter would drop every jar, `newestOf([])` would answer `at: 0`, and `serverDistStaleness` would return
   * null for every tree. A freshness guard that cannot fire is indistinguishable from a fresh dist, and
   * fifteen browser tiers would start trusting a dist nobody had checked.
   */
  it("resolves the modules the dist is actually built from, with no silent shrink to zero", () => {
    const dirs: string[] = serverDistSourceDirs();
    expect(dirs.length).toBeGreaterThanOrEqual(3);
    expect(dirs.some((d) => d.includes(`repository-core${sep}src${sep}main`))).toBe(true);
    expect(dirs.some((d) => d.includes(`repository-server${sep}src${sep}main`))).toBe(true);
  });

  /**
   * `repository-client` is *not* packaged into the dist, which is why editing it leaves this surface fresh and
   * the engine bundle stale — the two rules watch different trees, and that distinction is what `CLAUDE.md`
   * records as the reason a screen of red over one edited Java file names one guard and not the other.
   */
  it("does not reach repository-client, which the dist does not package", () => {
    const dirs: string[] = serverDistSourceDirs();
    expect(dirs.some((d) => d.includes(`repository-client${sep}src${sep}main`))).toBe(false);
  });
});
