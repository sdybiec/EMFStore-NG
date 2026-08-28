import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    // Only this package's own tests. `templates/*/test/` holds the starter tests that ship *inside* a generated app;
    // they are meant to run there, against that app's dependencies, and `npm run verify` runs them that way.
    include: ["test/**/*.test.mjs"],
  },
});
