/**
 * Web Locks orchestration for the engine runtime (ADR 0015 phase 2): **one writer per workspace across tabs**. Every
 * mutating engine operation (checkout, share, commit, update, remove) runs while holding an exclusive lock named for the
 * workspace, so two tabs — each with its own worker — cannot write the same workspace's registry/snapshots/pending log
 * concurrently and corrupt it. Read-only operations take no lock.
 */

/** The slice of `LockManager` used here: run `callback` while holding an exclusive lock named `name`. */
export interface LockManagerLike {
  request<T>(name: string, options: { mode?: "exclusive" | "shared" }, callback: () => Promise<T>): Promise<T>;
}

/** The lock name that serializes writers of one workspace. Distinct workspaces lock independently. */
export function workspaceWriteLockName(workspaceId: string): string {
  return `vellum:writer:${workspaceId}`;
}

/**
 * Runs `fn` while holding the workspace's exclusive write lock. If the host has no Web Locks API (an older browser, or a
 * non-browser test host without one injected), it runs `fn` directly — best-effort, on the single-context assumption.
 */
export async function withWorkspaceWriteLock<T>(
  workspaceId: string,
  fn: () => Promise<T>,
  locks?: LockManagerLike,
): Promise<T> {
  const manager = locks ?? defaultLockManager();
  if (!manager) {
    return fn(); // no Web Locks available — proceed without cross-tab serialization
  }
  return manager.request(workspaceWriteLockName(workspaceId), { mode: "exclusive" }, fn);
}

/** Adapts the host's `navigator.locks` (if present) to {@link LockManagerLike}. */
function defaultLockManager(): LockManagerLike | null {
  const locks = (globalThis as { navigator?: { locks?: unknown } }).navigator?.locks as
    | { request: (name: string, options: unknown, callback: () => Promise<unknown>) => Promise<unknown> }
    | undefined;
  if (!locks) {
    return null;
  }
  return {
    request: <T>(name: string, options: { mode?: "exclusive" | "shared" }, callback: () => Promise<T>): Promise<T> =>
      locks.request(name, options, () => callback()) as Promise<T>,
  };
}
