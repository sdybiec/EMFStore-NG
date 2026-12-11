import { defineConfig } from "vitest/config";

// The suite that runs a testkit workspace on the REAL transpiled engine. Separate from `npm test` on purpose: it
// needs the Maven-built engine bundle, which the npm-only workflow does not have, and a suite that skipped itself
// there would report a pass for tests that never ran. `npm run test:engine` runs it through the same runner CI uses
// (`e2e/run-testkit-engine.mjs`), which fails if the bundle is missing and checks the count CI publishes.
export default defineConfig({
  test: { include: ["test-engine/**/*.test.ts"] },
});
