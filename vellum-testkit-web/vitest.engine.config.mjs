import { defineConfig } from "vitest/config";

// The suite that runs a testkit workspace on the REAL transpiled engine. Separate from `npm test` on purpose: it
// needs the Maven-built engine bundle, which the npm-only workflow does not have, and a suite that skipped itself
// there would report a pass for tests that never ran. `npm run test:engine` fails if the bundle is missing.
export default defineConfig({
  test: { include: ["test-engine/**/*.test.ts"] },
});
