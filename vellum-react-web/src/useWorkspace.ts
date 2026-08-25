import { useCallback, useEffect, useRef, useState } from "react";
import type {
  WorkspaceFacade,
  CommitOutcome,
  CommitRebaseOutcome,
  UpdateOutcome,
  SyncOutcome,
} from "@vellum/client";

export interface UseWorkspaceResult<P = unknown> {
  /** The working project (base snapshot + pending applied), or null before the first read / when no facade is given. */
  project: P | null;
  /** The uncommitted local operations. */
  pending: unknown[];
  /** Whether the workspace has uncommitted local edits. */
  hasPending: boolean;
  /** The base version the workspace is anchored at, or null before the first read. */
  baseVersion: string | null;
  /** True while a mutation or refresh is in flight. */
  busy: boolean;
  /** The error from the last failed verb, or null. */
  error: unknown;
  /** Records local edits into the pending log, then refreshes the reactive reads. */
  edit: (ops: unknown[]) => Promise<void>;
  /** Pulls + reconciles the server's changes, then refreshes. */
  update: (policy?: string) => Promise<UpdateOutcome>;
  /** Sends the pending edits to the server, then refreshes. */
  commit: (message: string) => Promise<CommitOutcome>;
  /** Commit-first optimistic push (rebases on a stale base), then refreshes — the exactly-once-safe way to push. */
  commitWithRebase: (message: string, policy?: string) => Promise<CommitRebaseOutcome>;
  /** Update-then-commit, then refreshes. */
  sync: (message: string, policy?: string) => Promise<SyncOutcome>;
  /** Re-reads the working state from the engine (call from a version-event handler after a remote commit). */
  refresh: () => Promise<void>;
}

/**
 * Binds a {@link WorkspaceFacade} — the offline engine's per-project editing surface, running in a Web Worker (ADR 0015
 * phase 4) — to React state. It exposes the working state (`project` / `pending` / `hasPending` / `baseVersion`)
 * reactively and the SDK edit verbs (`edit` / `update` / `commit` / `commitWithRebase` / `sync`), each of which runs the
 * facade call and then re-reads the working state so the component re-renders. This is the offline-editing counterpart
 * to the online {@link useProjects} / {@link useVersionEvents} hooks.
 *
 * Pass `null` (e.g. before the workspace is opened) to hold an empty, inert binding. The hook does **not** open the
 * workspace — the app calls `facade.open()` / `facade.checkout()` — but it refreshes once the facade becomes non-null.
 * Wire auto-update by calling {@link UseWorkspaceResult.refresh} (or `update`) from a {@link useVersionEvents} handler.
 * Reads that resolve after the component unmounts (or after the facade changes) are ignored.
 */
export function useWorkspace<P = unknown>(facade: WorkspaceFacade | null): UseWorkspaceResult<P> {
  const [project, setProject] = useState<P | null>(null);
  const [pending, setPending] = useState<unknown[]>([]);
  const [hasPending, setHasPending] = useState(false);
  const [baseVersion, setBaseVersion] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  // Bumped on unmount and on every facade change so a read that resolves late (for the previous facade) is discarded.
  const generation = useRef(0);

  const refresh = useCallback(async () => {
    if (!facade) return;
    const gen = generation.current;
    // Reads never take the write lock, so fetching them together is safe and cheaper than serially.
    const [proj, pend, has, base] = await Promise.all([
      facade.project<P>(),
      facade.pending(),
      facade.hasPending(),
      facade.baseVersion(),
    ]);
    if (gen !== generation.current) return; // a newer facade / an unmount superseded this read
    setProject(proj);
    setPending(pend);
    setHasPending(has);
    setBaseVersion(base);
  }, [facade]);

  // Runs a mutating verb: mark busy, await it, refresh the reads, surface any error — always returning the outcome.
  const run = useCallback(
    async <T>(op: () => Promise<T>): Promise<T> => {
      const gen = generation.current;
      setBusy(true);
      setError(null);
      try {
        const out = await op();
        await refresh();
        return out;
      } catch (err) {
        if (gen === generation.current) setError(err);
        throw err;
      } finally {
        if (gen === generation.current) setBusy(false);
      }
    },
    [refresh],
  );

  const edit = useCallback((ops: unknown[]) => run(() => facade!.edit(ops)), [run, facade]);
  const update = useCallback((policy?: string) => run(() => facade!.update(policy)), [run, facade]);
  const commit = useCallback((message: string) => run(() => facade!.commit(message)), [run, facade]);
  const commitWithRebase = useCallback(
    (message: string, policy?: string) => run(() => facade!.commitWithRebase(message, policy)),
    [run, facade],
  );
  const sync = useCallback((message: string, policy?: string) => run(() => facade!.sync(message, policy)), [run, facade]);

  useEffect(() => {
    generation.current += 1;
    // Reset to the inert state for the new (or null) facade, then load its working state.
    setProject(null);
    setPending([]);
    setHasPending(false);
    setBaseVersion(null);
    setError(null);
    if (facade) void refresh();
    return () => {
      generation.current += 1; // discard any in-flight read on unmount
    };
  }, [facade, refresh]);

  return { project, pending, hasPending, baseVersion, busy, error, edit, update, commit, commitWithRebase, sync, refresh };
}
