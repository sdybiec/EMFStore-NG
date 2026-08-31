#!/usr/bin/env node
import { execFileSync } from "node:child_process";
import { existsSync, mkdtempSync, rmSync, symlinkSync } from "node:fs";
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
    check(
      `${framework}: the build emitted the three engine bundles`,
      ["bootstrap.bundle.js", "jre.bundle.js", "app.bundle.js"].every((f) => built.includes(`dist/engine/${f}`)),
    );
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
