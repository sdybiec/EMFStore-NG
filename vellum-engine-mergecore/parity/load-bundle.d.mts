/**
 * Types for the parts of `load-bundle.mjs` that TypeScript consumers import.
 *
 * <p>The runner side of the parity gate is plain ESM and stays that way — it runs under bare `node`, with no
 * build step, which is what lets a failing gate be re-run by copying one command out of CI. This file exists so
 * the one TypeScript consumer, `vellum-client-web/test/parity.test.ts`, can import the **shared** corpus loader
 * instead of re-reading the directory with a weaker floor of its own.
 *
 * <p>Only what is actually imported is declared. `loadFixtures` returns parsed JSON, so `unknown[]` is the
 * honest type: the caller casts to its own fixture shape, and a declaration that promised more than the loader
 * checks would be a claim this file cannot keep.
 */

/**
 * Every fixture in `vellum-client-web/parity/merge/`, after the corpus floors have been enforced — at least 19
 * fixtures, all eleven operation families, all thirteen value kinds. Throws rather than returning a shrunken
 * corpus, which is the point of importing it rather than re-reading the directory.
 */
export function loadFixtures(): unknown[];

/** The three bundle files of the build directory in evaluation order; refuses anything but exactly one per role. */
export function selectBundles(files: string[]): string[];
