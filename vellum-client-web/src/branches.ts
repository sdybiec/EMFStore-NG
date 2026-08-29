/**
 * Branches — the browser's view of a project's named lines of versions (spec §4.3, §6.2).
 *
 * <h2>The default branch is interop, not a preference</h2>
 *
 * {@link DEFAULT_BRANCH} must equal Java's `Branch.DEFAULT`. A freshly shared project lands on it, and every
 * read that takes a branch (`checkout`, `head`, `history`, `changes`) resolves against it when the caller does
 * not name one. Disagreeing with the server here does not produce a type error or a clear failure — it produces
 * a 404 on every read of a project that plainly exists, and, on the version-event stream, a filter that silently
 * matches nothing so auto-update never fires. Both were live in this client: the read gateways were aligned to
 * `"trunk"` when the SPA exercise hit the 404, and four other sites kept a `"main"` default that nothing
 * exercised, because every harness passes a branch explicitly.
 *
 * So there is exactly one constant, and everything that needs a default branch imports it.
 */

/** The branch a shared project starts on — Java's `Branch.DEFAULT`. */
export const DEFAULT_BRANCH = "trunk";

/** A branch as the server reports it: its name and the version its head points at. */
export interface BranchInfo {
  name: string;
  /** The head version id, when the server reported one. */
  head?: string;
}

/**
 * Rejects a branch name the server would refuse or that would corrupt a URL — checked here so the failure names
 * the input rather than arriving as a 400 from two layers away. Names travel as a query parameter and as a map key
 * in the version store, so whitespace and the path/query delimiters are out.
 */
export function isValidBranchName(name: unknown): name is string {
  return typeof name === "string" && name.length > 0 && name.length <= 255 && !/[\s/?#&=]/.test(name);
}

/** The shape {@link mergeBase} reads: a version and its first parent, as `GET /history` reports them. */
export interface VersionLink {
  id: string;
  previous?: string;
}

/**
 * The **fork point** of two branches: the most recent version on both of their first-parent chains.
 *
 * The server's `history` walks a branch head back to the project root, so two branches' histories share a prefix
 * ending at the version they diverged from. Returning the newest shared version — rather than, say, the root —
 * is what makes a merge carry only the work done *since* the fork; merging from the root would re-apply the
 * branch's entire history over the target and turn every long-settled edit into a fresh conflict.
 *
 * `theirs` is walked newest-first, so the result is guaranteed to lie on **their** chain — which is what
 * `getChanges(base, theirHead)` requires, since it walks back from `theirHead` through `previous`.
 *
 * Returns null when the two share no ancestor at all, which should be impossible within one project and is
 * therefore reported rather than papered over.
 */
export function mergeBase(ours: readonly VersionLink[], theirs: readonly VersionLink[]): string | null {
  const oursById = new Set(ours.map((v) => v.id));
  for (let i = theirs.length - 1; i >= 0; i -= 1) {
    const candidate = theirs[i]!;
    if (oursById.has(candidate.id)) return candidate.id;
  }
  return null;
}
