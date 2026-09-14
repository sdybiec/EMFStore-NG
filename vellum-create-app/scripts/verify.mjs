#!/usr/bin/env node
import { execFileSync } from "node:child_process";
import { existsSync, mkdtempSync, readdirSync, rmSync, symlinkSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { CHECKOUT_ROOT, ENGINE_BUNDLE_DIR, FRAMEWORKS, scaffold } from "../src/scaffold.mjs";

/**
 * Scaffolds every template and *builds* it — the check the vitest suite deliberately does not do.
 *
 * The drift guards in `test/scaffold.test.mjs` compare text; this compares behaviour. It is the only thing that
 * proves the generated Vite config, the engine plugin and the classic-worker setting still work together, because
 * every one of those fails at build or run time rather than at type-check time.
 *
 * Prerequisites, and it fails loudly rather than skipping when they are missing:
 *   1. the example apps have their dependencies installed (`npm install` in each `vellum-example-spa*`), which is
 *      where the generated apps borrow their `node_modules` from — a real `npm install` per app would re-download
 *      the same trees three times for no extra coverage;
 *   2. the J2CL engine bundle is built, so a successful build can be checked for actually emitting it:
 *      `mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package -DskipTests`.
 */

const checks = [];
function check(name, ok, detail = "") {
  checks.push({ name, ok, detail });
  process.stdout.write(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? `  ${detail}` : ""}\n`);
}

/** What the build actually left in `dist/engine`, for a failure that would otherwise be a bare `false`. */
function engineDirListing(app) {
  const dir = join(app, "dist", "engine");
  try {
    const entries = readdirSync(dir);
    return entries.length ? entries.join(", ") : "(directory exists but is EMPTY)";
  } catch {
    return "(no dist/engine directory at all)";
  }
}

/**
 * Vite's own asset lines, so "the bundles are missing" can be told apart from "this check is reading the wrong
 * stream". `execFileSync` returns stdout only; if a vite version prints its summary to stderr, every bundle
 * could be on disk and this check would still say no.
 */
function distLines(out) {
  const lines = out.split("\n").filter((l) => l.includes("dist/"));
  return lines.length ? `\n${lines.join("\n")}` : "(vite printed NO dist/ lines on stdout)";
}

const bundles = join(CHECKOUT_ROOT, ENGINE_BUNDLE_DIR);
if (!existsSync(bundles)) {
  process.stderr.write(
    `the transpiled engine is not built at ${bundles}\n` +
      "  build it with: mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package -DskipTests\n",
  );
  process.exit(1);
}

const workspace = mkdtempSync(join(tmpdir(), "create-vellum-app-verify-"));
try {
  for (const [framework, spec] of Object.entries(FRAMEWORKS)) {
    const modules = join(CHECKOUT_ROOT, spec.exampleDir, "node_modules");
    if (!existsSync(modules)) {
      process.stderr.write(`${spec.exampleDir} has no node_modules — run \`npm install\` there first\n`);
      process.exit(1);
    }

    const app = join(workspace, framework);
    scaffold({ target: app, framework, appName: `starter-${framework}` });
    // The generated app's dependency set is the example's, so borrowing its tree is exact rather than approximate.
    symlinkSync(modules, join(app, "node_modules"));

    const run = (label, argv) => {
      try {
        const out = execFileSync("npx", argv, { cwd: app, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
        check(`${framework}: ${label}`, true);
        return out;
      } catch (err) {
        check(`${framework}: ${label}`, false, `\n${err.stdout ?? ""}${err.stderr ?? ""}`);
        return "";
      }
    };

    const built = run("vite build", ["vite", "build"]);
    // A build that silently omitted the engine would still "succeed" — the plugin logs and serves nothing — so the
    // bundles being in the output is the assertion, not the exit code.
    //
    // THE DETAIL IS NOT DECORATION. This check reported a bare `false` on a GitHub runner while passing here on
    // both Node 20 and Node 22, with every prerequisite step green and the bundle directory built — and the log
    // said only "FAIL", so there was nothing to reason from and no way to tell these apart:
    //
    //   - the plugin found no bundles and emitted nothing        → dist/engine is absent or empty
    //   - the plugin emitted them and vite reported them elsewhere → dist/engine has the files, stdout does not
    //   - vite changed how it prints assets, or printed to stderr  → no `dist/` lines on stdout at all
    //
    // The first is a real defect, the second and third are this check being wrong about its instrument. A
    // verdict that cannot distinguish "the thing is broken" from "my way of looking at it stopped working" is
    // the same shape as every other absence in this repository, so the evidence goes next to the verdict.
    const wanted = ["bootstrap.bundle.js", "jre.bundle.js", "app.bundle.js"];
    const missing = wanted.filter((f) => !built.includes(`dist/engine/${f}`));
    check(`${framework}: the build emitted the three engine bundles`, missing.length === 0,
        missing.length === 0 ? "" : `missing from vite's output: ${missing.join(", ")}`
            + ` | dist/engine on disk: ${engineDirListing(app)}`
            + ` | vite's dist/ lines: ${distLines(built)}`);
    run("the starter tests pass", ["vitest", "run"]);
    run("typecheck", spec.typecheck ?? ["tsc", "--noEmit"]);
  }
} finally {
  rmSync(workspace, { recursive: true, force: true });
}

const failed = checks.filter((c) => !c.ok);

/**
 * Anti-vacuity floor: four checks per framework (scaffold, build, starter tests, typecheck) across three
 * frameworks. This reports `${checks.length}/${checks.length}`, so a `FRAMEWORKS` map that lost an entry — or a
 * loop that returned early — would print a shorter green and exit 0. That was survivable while a person ran this
 * and knew what the number should be; it runs unattended now.
 *
 * A floor, not an exact match: adding a framework or a per-template check never trips it.
 */
const MINIMUM = 12;
if (checks.length < MINIMUM) {
  process.stdout.write(`\nFAILED: only ${checks.length} checks ran, expected at least ${MINIMUM}`
    + ` (${Object.keys(FRAMEWORKS).length} frameworks × 4)\n`);
  process.exit(1);
}
process.stdout.write(
  failed.length === 0
    ? `\ncreate-vellum-app: ${checks.length}/${checks.length} checks pass — every template scaffolds, builds with ` +
        `the engine bundles emitted, typechecks, and passes its own starter tests\n`
    : `\ncreate-vellum-app: ${failed.length} of ${checks.length} checks FAILED: ${failed.map((c) => c.name).join(", ")}\n`,
);
process.exit(failed.length === 0 ? 0 : 1);
