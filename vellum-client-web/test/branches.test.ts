import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { DEFAULT_BRANCH, isValidBranchName } from "../src/branches.js";

/**
 * The default branch is a **cross-language constant**, and the only kind of drift this repository has repeatedly
 * shipped: a value that is correct in one file, wrong in another, and never disagrees loudly.
 *
 * When the client and the server disagree about it nothing throws at the boundary. Every read of a real project
 * 404s, and — worse, because it looks like nothing at all — the version-event filter stops matching, so auto-update
 * simply never fires. That is how a `"main"` default survived in four files while every harness passed `"trunk"`
 * explicitly and stayed green.
 *
 * So this reads Java's `Branch.DEFAULT` out of the source and compares. It is the same technique as the doc guards:
 * the assertion is against the other language's actual text, not against a second copy of the belief.
 */

const here = dirname(fileURLToPath(import.meta.url));
const BRANCH_JAVA = resolve(here, "..", "..", "repository-core/src/main/java/com/humanfactor/emf/repository/version/Branch.java");

describe("DEFAULT_BRANCH", () => {
  it("equals Java's Branch.DEFAULT, read from the source", () => {
    const java = readFileSync(BRANCH_JAVA, "utf8");
    const declared = /String\s+DEFAULT\s*=\s*"([^"]+)"/.exec(java);

    expect(declared, `no Branch.DEFAULT declaration found in ${BRANCH_JAVA}`).not.toBeNull();
    expect(DEFAULT_BRANCH).toBe(declared![1]);
  });

  it("is what every branch-defaulting site actually uses", () => {
    // A grep, because the failure mode is a *second* hard-coded default appearing somewhere new — which no
    // behavioural test catches, since a fresh literal that matches today's value is indistinguishable from the
    // constant until the day the server's default changes.
    const sources = [
      "src/gateways.ts",
      "src/runtime/workspace-host.ts",
      "src/workspace/registry.ts",
      "src/realtime/auto-update.ts",
    ];
    for (const relative of sources) {
      const text = readFileSync(resolve(here, "..", relative), "utf8");
      const literals = text
        .split("\n")
        .filter((line) => /branch/i.test(line) && /\?\?\s*"/.test(line))
        .map((line) => line.trim());
      expect(literals, `${relative} defaults a branch to a literal instead of DEFAULT_BRANCH`).toEqual([]);
    }
  });
});

describe("isValidBranchName", () => {
  it("accepts the names a server accepts", () => {
    expect(isValidBranchName("trunk")).toBe(true);
    expect(isValidBranchName("second-edition")).toBe(true);
    expect(isValidBranchName("release/2.0".replace("/", "-"))).toBe(true);
  });

  it("rejects what would silently corrupt a URL or a store key", () => {
    expect(isValidBranchName("")).toBe(false);
    expect(isValidBranchName("with space")).toBe(false);
    expect(isValidBranchName("a/b")).toBe(false); // a path segment split
    expect(isValidBranchName("a?b")).toBe(false); // a query delimiter
    expect(isValidBranchName("a&b=c")).toBe(false);
    expect(isValidBranchName("x".repeat(256))).toBe(false);
    expect(isValidBranchName(null)).toBe(false);
  });
});
