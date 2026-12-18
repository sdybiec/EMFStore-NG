import { defineConfig } from "vitest/config";

// Sapwood comes from npm (@emf-sapwood/core and @emf-sapwood/xmi, pinned in package.json); until 0.1.0 was published it
// was reached by path into a sibling checkout, which this file used to require.
export default defineConfig({
  test: { include: ["test/**/*.test.ts", "example/**/*.test.ts"], testTimeout: 120_000 },
});
