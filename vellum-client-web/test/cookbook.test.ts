import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it, vi } from "vitest";
import { connect, editOffline, resolveAConflict, manageLocalState, openLocalWorkspace } from "../cookbook/cookbook.js";
import { WorkspaceAdmin } from "../src/admin/workspace-admin.js";
import type { ChangePackageBody, SyncEndpoint, WireLog } from "../src/runtime/workspace-host.js";
import { mockFetch } from "./support.js";

/**
 * Runs every web-cookbook recipe and asserts `docs/vellum-web-cookbook.md` quotes them verbatim — the Java tier's
 * `CookbookTest` discipline applied to the browser SDK. Two separate guarantees:
 *
 * 1. **the recipes work** — each is executed here against the in-process stack, so a recipe that stops compiling or
 *    stops behaving fails a named test rather than rotting quietly in a document; and
 * 2. **the doc has not drifted** — {@link docBlocksMatchTheRecipes} compares every `#region` body against the doc's
 *    corresponding fenced block, in *both* directions, so neither an un-quoted recipe nor an orphaned doc block passes.
 *
 * The second is the one that pays rent over time, and it is fault-injectable: change one character in either file and
 * the assertion fails naming the recipe id.
 */

const here = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(here, "..", "..");

/**
 * Recipe sources the doc may quote. Add a package here when its recipes land — the guard is repo-wide on purpose, so
 * one document can cover four packages while each package still *runs* its own recipes in its own suite.
 */
const RECIPE_SOURCES = [
  "vellum-client-web/cookbook/cookbook.ts",
  "vellum-react-web/cookbook/cookbook.tsx",
  "vellum-svelte-web/cookbook/cookbook.ts",
  "vellum-vue-web/cookbook/cookbook.ts",
  "vellum-testkit-web/cookbook/cookbook.ts",
];
const COOKBOOK_DOC = "docs/vellum-web-cookbook.md";

// ---- the scriptable server the recipes run against ---------------------------------------------------------------

/** A minimal in-memory {@link SyncEndpoint}: enough to check out, commit, and hand back incoming changes. */
class ScriptedServer implements SyncEndpoint {
  head = "v0";
  incoming: unknown = [];
  private seq = 1;
  async headOf(): Promise<string> {
    return this.head;
  }
  async getChanges(): Promise<unknown> {
    return this.incoming;
  }
  async checkout(): Promise<{ project: unknown; version: string }> {
    return { project: { elements: ["doc"] }, version: this.head };
  }
  async checkoutVersion(_p: string, version: string): Promise<{ project: unknown; version: string }> {
    return { project: { elements: ["doc"] }, version };
  }
  async share(_p: string, _initial: unknown, _log: WireLog): Promise<{ version: string }> {
    return { version: "v1" };
  }
  async commit(
    _projectId: string,
    branch: string,
    _expectedBase: string,
    _body: ChangePackageBody,
    _log: WireLog,
  ): Promise<{ version: string; branch: string; sequence: number }> {
    this.head = `v${++this.seq}`;
    return { version: this.head, branch, sequence: this.seq };
  }
}

describe("cookbook recipes", () => {
  it("1 · connect — signs in and reads the catalog", async () => {
    const fetch = mockFetch((call) => {
      if (call.url.endsWith("/readyz")) return { json: { ready: true } };
      if (call.url.endsWith("/login")) return { json: { sessionId: "s-1" } };
      return { json: { projects: ["notes"] } }; // GET /projects wraps the ids
    });

    expect(await connect("https://vellum.example", fetch.fetch)).toEqual(["notes"]);
  });

  it("2 · offline edit — records while offline, then pushes", async () => {
    const { ws } = openLocalWorkspace(new ScriptedServer());

    const out = await editOffline(ws);

    expect(out.pendingWhileOffline).toBe(2); // both edits survived in the pending log
    expect(out.version).not.toBe("v0"); // the push advanced the head
    expect(await ws.hasPending()).toBe(false); // …and cleared the log
  });

  it("3 · resolve a conflict — parks the pairs, then re-merges under a policy", async () => {
    const server = new ScriptedServer();
    server.incoming = [{ op: "setAttribute", element: "doc", feature: "title", value: "theirs" }];
    const { ws } = openLocalWorkspace(server);
    await ws.checkout();
    await ws.edit([{ op: "setAttribute", element: "doc", feature: "title", value: "mine" }]);
    server.head = "v9"; // the server moved on, so the update has something to reconcile

    const log = vi.spyOn(console, "log").mockImplementation(() => {});
    try {
      const out = await resolveAConflict(ws);
      expect(out.parked).toBeGreaterThan(0);
      expect(out.status).toBe("MERGED");
      expect(log).toHaveBeenCalled(); // the recipe showed the inbox
    } finally {
      log.mockRestore();
    }
  });

  it("4 · local state — reports usage and guards the destructive verb", async () => {
    const { ws, store, registry } = openLocalWorkspace(new ScriptedServer());
    await ws.checkout();
    await registry.register({ projectId: "doc", branch: "trunk", baseVersion: "v0" });
    const admin = new WorkspaceAdmin({ registry, store, facadeFor: () => ws });

    const clean = await manageLocalState(admin, "doc");
    expect(clean.open).toBe(1);
    expect(clean.snapshotBytes).toBeGreaterThan(0);
    expect(clean.discarded).toBe(true); // nothing unsynced, so revert ran

    await ws.edit([{ op: "setAttribute", element: "doc", feature: "title", value: "unsynced" }]);
    const dirty = await manageLocalState(admin, "doc");
    expect(dirty.discarded).toBe(false); // the guard held the work back
    expect(await ws.hasPending()).toBe(true);
  });
});

// ---- the anti-drift guard ----------------------------------------------------------------------------------------

const REGION = /\/\/ #region (\S+)\n([\s\S]*?)\n[ \t]*\/\/ #endregion \1/g;
const DOC_BLOCK = /<!-- recipe: (\S+) -->\s*\n```tsx?\n([\s\S]*?)\n```/g;

/** Every `#region id` body across the recipe sources, dedented — id → code. */
function regionsOf(sources: string[]): Map<string, string> {
  const out = new Map<string, string>();
  for (const relative of sources) {
    const source = readFileSync(resolve(repoRoot, relative), "utf8");
    for (const [, id, body] of source.matchAll(REGION)) {
      if (out.has(id!)) throw new Error(`duplicate recipe region '${id}' — ids must be unique across sources`);
      out.set(id!, dedent(body!));
    }
  }
  return out;
}

/** Every `<!-- recipe: id -->` fenced block in the doc — id → code. */
function docBlocks(markdown: string): Map<string, string> {
  const out = new Map<string, string>();
  for (const [, id, body] of markdown.matchAll(DOC_BLOCK)) {
    out.set(id!, trimEnds(body!));
  }
  return out;
}

/** Drop the common leading indentation and any trailing whitespace, so quoting can re-indent freely. */
function dedent(block: string): string {
  const lines = block.split("\n");
  const indents = lines.filter((l) => l.trim() !== "").map((l) => l.length - l.trimStart().length);
  const indent = indents.length === 0 ? 0 : Math.min(...indents);
  return trimEnds(lines.map((l) => (l.trim() === "" ? "" : l.slice(indent))).join("\n"));
}

function trimEnds(block: string): string {
  return block
    .split("\n")
    .map((l) => (l.trim() === "" ? "" : l.replace(/\s+$/, "")))
    .join("\n")
    .trim();
}

describe("cookbook doc", () => {
  it("quotes every recipe verbatim, and quotes nothing else", () => {
    const regions = regionsOf(RECIPE_SOURCES);
    const blocks = docBlocks(readFileSync(resolve(repoRoot, COOKBOOK_DOC), "utf8"));

    expect(regions.size).toBeGreaterThan(0); // a guard that guards nothing is worse than none
    expect([...blocks.keys()].sort()).toEqual([...regions.keys()].sort());
    for (const [id, code] of regions) {
      expect(blocks.get(id), `cookbook block '${id}' has drifted from its source region — re-quote it`).toBe(code);
    }
  });
});
