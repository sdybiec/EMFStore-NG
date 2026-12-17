import { defineConfig, mergeConfig } from "vitest/config";
import base from "./vitest.config.mjs";

// ADR 0022 phase 4: the measurements, one process with the collector exposed so every heap figure is taken after a full
// collection. Run with `npx vitest run --config vitest.measure.config.mjs`; the ordinary `npx vitest run` skips them.
export default mergeConfig(base, defineConfig({
  test: {
    include: ["measure/**/*.measure.ts"],
    testTimeout: 1_800_000,
    hookTimeout: 1_800_000,
    pool: "forks",
    poolOptions: { forks: { singleFork: true, execArgv: ["--expose-gc", "--max-old-space-size=8192"] } },
  },
}));
