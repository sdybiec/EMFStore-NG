import { describe, expect, it } from "vitest";

// @ts-expect-error — plain .mjs loader, shared by the parity harnesses and the tier runner; no types published.
import { linkedPackages, staleDependencyDists, staleLinkedDists } from "../../vellum-engine-mergecore/parity/freshness.mjs";

/**
 * **The third freshness surface: the `file:`-linked package dists.**
 *
 * The engine bundle and the server dist each refuse loudly when they are behind their sources, naming the file
 * that aged them. The JavaScript dists had no such rule, and the gap had a shape the other two do not: the only
 * way an unbuilt dist announced itself was `Cannot find module '@vellum/svelte'`, which is the *missing* case.
 * A dist that is present but was built before `vellum-client-web/src` last changed let every check that reads it
 * pass against the previous version of the client and say nothing at all.
 *
 * <h2>Why these tests describe graphs instead of making directories stale</h2>
 *
 * `staleLinkedDists` is pure over `{links, source, distAt}`, for `selectBundles`' reason: arranging real
 * directories into each of these states means a build per case, and the rule is then only ever exercised by the
 * states a container happens to be in. A described graph covers the ordering and the propagation in milliseconds.
 * The one thing it cannot cover is the reading of the filesystem, which the last test here does against the real
 * checkout.
 */

/** A package as the rule sees it. `at` values are relative numbers — only their order matters. */
function pkg(dir: string, { links = [] as string[], srcAt = 0, srcPath = `${dir}/src/index.ts`, distAt = null as number | null } = {}) {
  return [dir, { dir, name: `@vellum/${dir}`, links, source: { at: srcAt, path: srcPath }, distAt }] as const;
}

const graph = (...entries: ReturnType<typeof pkg>[]) => new Map(entries as unknown as [string, unknown][]);

describe("staleLinkedDists", () => {
  it("says nothing about a dist built after its own sources", () => {
    const g = graph(pkg("client", { srcAt: 10, distAt: 20 }));
    expect(staleLinkedDists(g, ["client"])).toEqual([]);
  });

  it("names the package, the source file that aged it, and the one command that fixes it", () => {
    const g = graph(pkg("client", { srcAt: 30, srcPath: "client/src/endpoint.ts", distAt: 20 }));
    expect(staleLinkedDists(g, ["client"])).toEqual([
      { what: "@vellum/client's dist", source: "client/src/endpoint.ts", hint: "npm --prefix client run build" },
    ]);
  });

  it("ages a dist when an upstream package's SOURCES moved, not merely when its dist was rebuilt", () => {
    // The adapter's own sources are ancient and its dist is newer than them, so a per-package rule sees nothing.
    // What makes it stale is the client source edit behind it — the exact case that went unnoticed.
    const g = graph(
      pkg("client", { srcAt: 30, srcPath: "client/src/endpoint.ts", distAt: 40 }),
      pkg("svelte", { links: ["client"], srcAt: 10, distAt: 20 }),
    );
    expect(staleLinkedDists(g, ["svelte"]).map((s: { what: string; source: string }) => [s.what, s.source]))
      .toEqual([["@vellum/svelte's dist", "client/src/endpoint.ts"]]);
  });

  it("propagates through a chain, deepest dependency first, so the rebuilds come out runnable in order", () => {
    const g = graph(
      pkg("client", { srcAt: 30, srcPath: "client/src/endpoint.ts", distAt: 20 }),
      pkg("svelte", { links: ["client"], srcAt: 10, distAt: 25 }),
      pkg("app", { links: ["svelte"], srcAt: 10, distAt: 26 }),
    );
    expect(staleLinkedDists(g, ["app"]).map((s: { hint: string }) => s.hint)).toEqual([
      "npm --prefix client run build",
      "npm --prefix svelte run build",
      "npm --prefix app run build",
    ]);
  });

  it("reports each stale dist once, however many paths through the graph reach it", () => {
    const g = graph(
      pkg("client", { srcAt: 30, distAt: 20 }),
      pkg("svelte", { links: ["client"], srcAt: 10, distAt: 40 }),
      pkg("vue", { links: ["client"], srcAt: 10, distAt: 40 }),
      pkg("app", { links: ["svelte", "vue", "client"], srcAt: 10, distAt: 40 }),
    );
    expect(staleLinkedDists(g, ["app"]).map((s: { hint: string }) => s.hint))
      .toEqual(["npm --prefix client run build"]);
  });

  it("leaves an unbuilt dist alone — a consumer of one says `Cannot find module` itself, loudly", () => {
    const g = graph(pkg("client", { srcAt: 30, distAt: null }));
    expect(staleLinkedDists(g, ["client"])).toEqual([]);
  });

  it("checks only what was asked for and its dependencies, not every package in the checkout", () => {
    const g = graph(
      pkg("client", { srcAt: 10, distAt: 20 }),
      pkg("desktop", { links: ["client"], srcAt: 30, distAt: 20 }),
      pkg("svelte", { links: ["client"], srcAt: 10, distAt: 20 }),
    );
    expect(staleLinkedDists(g, ["svelte"])).toEqual([]);
  });

  it("breaks a `file:` cycle rather than recursing until the stack goes", () => {
    const g = graph(
      pkg("a", { links: ["b"], srcAt: 30, distAt: 20 }),
      pkg("b", { links: ["a"], srcAt: 10, distAt: 40 }),
    );
    expect(staleLinkedDists(g, ["a"]).map((s: { hint: string }) => s.hint)).toEqual(["npm --prefix a run build"]);
  });

  it("ignores a `file:` spec that points at nothing, instead of reading it as fresh-at-zero", () => {
    const g = graph(pkg("app", { links: ["gone"], srcAt: 10, distAt: 20 }));
    expect(staleLinkedDists(g, ["app", "gone"])).toEqual([]);
  });
});

describe("staleDependencyDists", () => {
  /**
   * The exclusion that decides whether the guard is usable at all. `vellum-client-web`'s own typecheck and test
   * compile from `src` and never read `dist`; the five `run-spa-*` tiers rebuild `vellum-example-spa/dist`
   * themselves. Checking a dependant's own dist would refuse seven checks that handle the edit correctly, and a
   * guard that cries on a correct tree is a guard somebody turns off.
   */
  it("checks what a package LINKS, never the dist the package builds for itself", () => {
    const g = graph(
      pkg("client", { srcAt: 10, distAt: 20 }),
      pkg("app", { links: ["client"], srcAt: 30, distAt: 20 }),
    );
    expect(staleLinkedDists(g, ["app"])).toHaveLength(1);
    expect(staleDependencyDists(g, ["app"])).toEqual([]);
  });

  it("still reaches a linked dist that is stale", () => {
    const g = graph(
      pkg("client", { srcAt: 30, distAt: 20 }),
      pkg("app", { links: ["client"], srcAt: 10, distAt: 40 }),
    );
    expect(staleDependencyDists(g, ["app"]).map((s: { hint: string }) => s.hint))
      .toEqual(["npm --prefix client run build"]);
  });

  it("says nothing for a package that links nothing, which is how most tiers are left unaffected", () => {
    const g = graph(pkg("client", { srcAt: 30, distAt: 20 }));
    expect(staleDependencyDists(g, ["client", "absent"])).toEqual([]);
  });
});

describe("linkedPackages, against this checkout", () => {
  it("finds the packages by reading the directory, with @vellum/client among them", () => {
    const found = linkedPackages();
    expect(found.get("vellum-client-web").name).toBe("@vellum/client");
    expect(found.get("vellum-client-web").links).toEqual([]);
  });

  /**
   * The claim that makes "derived, not listed" worth anything: a `file:` spec naming a directory this reader does
   * not treat as a package would be an edge the guard cannot follow, and the dist behind it would go unchecked
   * with nothing saying so. The engine bundle's over-refusal is deliberate; an under-refusal here would not be.
   */
  it("resolves every `file:` spec in the checkout to a package it knows", () => {
    const found = linkedPackages();
    const dangling = [...found.values()].flatMap((p: { dir: string; links: string[] }) =>
      p.links.filter((link) => !found.has(link)).map((link) => `${p.dir} -> ${link}`));
    expect(dangling).toEqual([]);
  });

  it("reads at least one real link, so a reader that silently found none would fail here", () => {
    const linked = [...linkedPackages().values()].filter((p: { links: string[] }) => p.links.length > 0);
    expect(linked.length).toBeGreaterThan(0);
  });
});
