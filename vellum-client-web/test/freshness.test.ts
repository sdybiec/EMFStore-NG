import { describe, expect, it } from "vitest";
import { mkdirSync, mkdtempSync, utimesSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, sep } from "node:path";

// Kept on one line: the directive below suppresses the error on the line that follows it, and splitting this
// import across two put the untyped-module error on the second, where nothing covered it.
// @ts-expect-error — plain .mjs loader, shared by the parity harnesses and the tier runner; no types published.
import { linkedPackages, moduleOfJar, serverDistSourceDirs, serverDistStaleness, staleDependencyDists, staleLinkedDists } from "../../vellum-engine-mergecore/parity/freshness.mjs";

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

/**
 * **The second freshness surface, which until now no test could reach.**
 *
 * The ledger entry that declined to test `staleArtifacts` gave a reason — its three computations "are covered by
 * `freshness.test.ts` at the level below" — and that was true of the dist links above and of neither of the
 * other two. The server dist's rule was computed inline in `vellum-client-web/e2e/harness.mjs`, which imports
 * `playwright` from its own `package.json`, so this tier could not import it at all: the surface was untestable
 * by construction and the justification for leaving it so was the thing nothing checked.
 *
 * <h2>Why these tests build a dist instead of describing one</h2>
 *
 * The opposite choice from the described graphs above, for the opposite reason. `staleLinkedDists` is pure over
 * a graph, so a description covers all of it. This rule *is* the filesystem reading — a jar name becomes a
 * module directory becomes an mtime — and that chain is the whole of what can break. A few temp directories
 * with explicit mtimes cost milliseconds and no build, and they cover the part the described form cannot.
 */
describe("moduleOfJar", () => {
  it("maps a packaged jar back to the module that built it", () => {
    expect(moduleOfJar("repository-core-0.2.3.jar")).toBe("repository-core");
    expect(moduleOfJar("repository-core-0.2.3-SNAPSHOT.jar")).toBe("repository-core");
  });

  it("strips the version from a third-party jar too, digits in the name and all", () => {
    expect(moduleOfJar("jetty-http2-common-12.0.36.jar")).toBe("jetty-http2-common");
    expect(moduleOfJar("jakarta.enterprise.cdi-api-4.0.1.jar")).toBe("jakarta.enterprise.cdi-api");
  });

  /**
   * **Pinned as it is, with what it costs written down rather than fixed.** `-SNAPSHOT` is the only qualifier
   * the pattern knows, so a version scheme with any other (`-RC1`, `.Final`) leaves the whole filename standing,
   * no module directory matches it, and the caller's `existsSync` filter drops that module — the dist's inputs
   * shrink and its guard goes dark over whatever it dropped, silently, which is the one failure mode this
   * repository's own rule calls never fine.
   *
   * Widening the pattern would be a change to what a guard computes, so it is raised and not taken; the floor
   * two blocks down is what makes the day it matters loud instead of silent.
   */
  it("does NOT strip a qualifier it does not know, which is what the population floor below exists for", () => {
    expect(moduleOfJar("repository-core-0.2.3-RC1.jar")).toBe("repository-core-0.2.3-RC1.jar");
  });
});

describe("serverDistStaleness, over a built dist", () => {
  /** A dist holding `jars`, beside module directories for `modules`, with every source at `srcAt` seconds. */
  function tree({ jars, modules, srcAt, distAt }:
      { jars: string[]; modules: string[]; srcAt: number; distAt: number }) {
    const root = mkdtempSync(join(tmpdir(), "vellum-dist-"));
    const lib = join(root, "dist", "lib");
    mkdirSync(lib, { recursive: true });
    for (const jar of jars) {
      const at = join(lib, jar);
      writeFileSync(at, "");
      utimesSync(at, distAt, distAt);
    }
    for (const module of modules) {
      const src = join(root, module, "src", "main");
      mkdirSync(src, { recursive: true });
      const at = join(src, "Thing.java");
      writeFileSync(at, "");
      utimesSync(at, srcAt, srcAt);
    }
    return { root, dist: join(root, "dist") };
  }

  it("says nothing when the dist was packaged after its modules' sources", () => {
    const t = tree({ jars: ["repository-core-1.0.0.jar"], modules: ["repository-core"], srcAt: 1_000, distAt: 2_000 });
    expect(serverDistStaleness(t.dist, t.root)).toBeNull();
  });

  it("names the source file that aged it and the one command that rebuilds it", () => {
    const t = tree({ jars: ["repository-server-1.0.0.jar"], modules: ["repository-server"], srcAt: 2_000, distAt: 1_000 });
    expect(serverDistStaleness(t.dist, t.root)).toEqual({
      what: "the server dist",
      source: join(t.root, "repository-server", "src", "main", "Thing.java"),
      hint: "mvn -pl repository-dist -am package -DskipTests",
    });
  });

  /**
   * The dist is mostly third-party jars — 38 of the 41 in this checkout — and a jar with no sibling module
   * contributes no source root. Asserted because the failure is in the quiet direction: were a stripped name to
   * collide with some unrelated directory, that directory's mtime would start deciding whether the server dist
   * is stale.
   */
  it("counts only jars that name a module directory in the checkout", () => {
    const t = tree({
      jars: ["repository-core-1.0.0.jar", "jetty-server-12.0.36.jar", "slf4j-api-2.0.16.jar"],
      modules: ["repository-core"],
      srcAt: 1_000,
      distAt: 2_000,
    });
    expect(serverDistSourceDirs(t.dist, t.root)).toEqual([join(t.root, "repository-core", "src", "main")]);
  });

  /**
   * Absent is null, which is the engine bundle rule's documented convention and a change from the inline
   * version: that one called `readdirSync` on `lib/` with no existence check. Safe where it was called from —
   * `requirePrereqs` skips on a missing `lib/` before it gets here — and not safe in the by-hand pre-flight
   * `CLAUDE.md` tells a reader to run on any tree, which is the caller that would have hit it.
   */
  it("reports nothing for a dist that was never built, rather than throwing", () => {
    expect(serverDistStaleness(join(tmpdir(), "vellum-no-such-dist"), tmpdir())).toBeNull();
  });
});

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
