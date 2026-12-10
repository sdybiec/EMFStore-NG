/**
 * Types for the parts of `journal-mirror.mjs` that TypeScript consumers import: only the layout, which
 * `vellum-client-web/test/snapshot-journal.test.ts` pins against the TypeScript implementation.
 */
export function checkpointBytes(version: string, projectJson: string): Uint8Array;
export function readCheckpoint(bytes: Uint8Array): { version: string | null; projectJson: string };
