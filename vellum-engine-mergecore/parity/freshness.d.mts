/**
 * Types for the parts of `freshness.mjs` that TypeScript consumers import — the testkit's engine-backed suite, which
 * runs the transpiled engine and so owes it the same freshness refusal every other consumer gets. Only what is
 * imported is declared.
 */

/** Where this checkout's engine build lands. */
export const BUNDLE_DIR: string;

/** Throws, naming the source that aged it and the rebuild command, when the engine bundle is older than its sources. */
export function requireFreshEngineBundle(): void;
