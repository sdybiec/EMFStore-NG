import { existsSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { defineConfig } from "vitest/config";

// Sapwood is reached by path, not declared as a `file:` dependency, as in the spike: this repository's dist-freshness guard follows every
// `file:` link in the checkout and refuses one it cannot (vellum-client-web/test/freshness.test.ts), and a Sapwood
// checkout is not part of this repository. SAPWOOD_DIR names it; the default is a sibling of this repository.
const sapwood = process.env.SAPWOOD_DIR ?? fileURLToPath(new URL("../../sapwood", import.meta.url));
const dist = (pkg) => `${sapwood}/packages/${pkg}/dist/index.js`;
for (const pkg of ["core", "xmi"]) {
  if (!existsSync(dist(pkg))) {
    throw new Error(`no built Sapwood at ${sapwood}: clone it there and run \`npm ci && npm run build\`, or set SAPWOOD_DIR`);
  }
}

export default defineConfig({
  test: { include: ["test/**/*.test.ts", "example/**/*.test.ts"], testTimeout: 120_000 },
  resolve: { alias: { "@sapwood/core": dist("core"), "@sapwood/xmi": dist("xmi") } },
});
