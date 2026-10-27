import { readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

/**
 * **One place resolves the browser, and this is what keeps it one place.**
 *
 * `playwright install` is unavailable in this environment, so a tier that launches Chromium has to find the
 * pre-installed build itself. `harness.mjs` exports `resolveHeadlessShell` for that, and its docstring says so.
 * Six tiers had a **verbatim copy** of it inlined instead, as `const headShell = () => {…}`.
 *
 * <p>Then a container image renamed the path inside the browsers directory —
 * `chromium_headless_shell-*&#47;chrome-linux/headless_shell` became
 * `chrome-headless-shell-linux64/chrome-headless-shell` — and every copy broke at once. Fixing the export
 * repaired nine tiers and **none of the six**, which then failed a second time in the same run with the same
 * message. That is the cost of a copied rule stated exactly: the fix and the bug were in the same file set and
 * the sweep still came back red.
 *
 * <p>So the rule is enforced by use. These tests fail on the copy, not on the breakage it eventually causes,
 * which is the difference between catching this in a second and catching it in a fifteen-tier sweep.
 */
const E2E = join(__dirname, "..", "e2e");

const runners = readdirSync(E2E).filter((f) => f.endsWith(".mjs")).sort();
const sourceOf = (f: string) => readFileSync(join(E2E, f), "utf8");

describe("browser resolution lives in harness.mjs alone", () => {
  it("finds the runners, so a zero-length sweep cannot pass this file", () => {
    expect(runners.length).toBeGreaterThan(10);
    expect(runners).toContain("harness.mjs");
  });

  it("names PLAYWRIGHT_BROWSERS_PATH in exactly one file", () => {
    const naming = runners.filter((f) => sourceOf(f).includes("PLAYWRIGHT_BROWSERS_PATH"));
    expect(naming).toEqual(["harness.mjs"]);
  });

  it("calls chromium.executablePath() — the last-resort fallback — in exactly one file", () => {
    const naming = runners.filter((f) => sourceOf(f).includes("executablePath()"));
    expect(naming).toEqual(["harness.mjs"]);
  });

  /**
   * The positive half. The two above would also pass if a tier launched Chromium with no `executablePath` at
   * all, which is the other way to get `executable doesn't exist`: Playwright would then look for the build its
   * own version expects, and that build is on disk only if the image and the package were provisioned together.
   */
  it("gives every launch an executablePath that came from the harness", () => {
    const offenders = [];
    for (const file of runners) {
      const source = sourceOf(file);
      for (const [launch] of source.matchAll(/chromium\.launch\(([^)]*)\)/g)) {
        if (!launch.includes("resolveHeadlessShell()") && !launch.includes("executablePath: shell")) {
          offenders.push(`${file}: ${launch.trim()}`);
        }
      }
    }
    expect(offenders).toEqual([]);
  });

  it("still exports the resolver the tiers import", () => {
    expect(sourceOf("harness.mjs")).toContain("export function resolveHeadlessShell(");
  });
});
