import { DEFAULT_BRANCH, branchSlot, isValidBranchName } from "../branches.js";
import type { BranchInfo } from "../branches.js";
import type { WorkspaceFacade } from "../runtime/facade.js";

/**
 * Keeps one workspace per branch of a project, and tracks which one the app is looking at.
 *
 * <h2>Why this is a helper and not a method on the workspace</h2>
 *
 * A {@link WorkspaceFacade} is bound to one branch for its lifetime, because its two durable pieces are: the pending
 * log holds operations recorded against *that* branch's base, and the snapshot is that branch's state. Repointing a
 * live workspace at another branch would strand both. So switching branches means holding a second workspace, and
 * the only question is who owns the bookkeeping. This does.
 *
 * <h2>The part that is not bookkeeping</h2>
 *
 * Each branch gets **its own storage slot** ({@link branchSlot}). That is not a detail: a `WorkspaceStore`'s default
 * slot is the project id, so two workspaces on two branches of one project would write the same snapshot and the
 * loser's uncommitted work would simply vanish — no error, no conflict, just missing edits. `openOn` receives the
 * slot and must use it (`WorkspaceHostDeps.slot`, and a pending log of its own).
 *
 * <h2>Switching is safe, and that is the point</h2>
 *
 * Because each branch's work is durable and separate, {@link switchTo} never needs to discard anything: leaving a
 * branch with uncommitted edits parks them, and coming back finds them. So there is deliberately **no destructive
 * guard** here — refusing to switch would protect nothing. {@link unsyncedBranches} exists so a UI can badge which
 * parked branches still have work, which is the honest thing to show instead.
 */
export interface BranchWorkspacesDeps {
  /** The project every branch here belongs to. */
  projectId: string;
  /**
   * Opens a workspace for one branch. The app owns worker lifecycle, so it builds the host — and **must** pass the
   * supplied `slot` to `WorkspaceHostDeps.slot` and give the workspace its own pending log, or the branches will
   * share durable state and lose each other's edits.
   */
  openOn: (context: { projectId: string; branch: string; slot: string }) => Promise<OpenBranch> | OpenBranch;
  /** The branch to start on. Defaults to {@link DEFAULT_BRANCH}. */
  initial?: string;
}

/** One opened branch workspace: the facade, and how to release whatever the app built behind it. */
export interface OpenBranch {
  facade: WorkspaceFacade;
  /** Releases the worker/RPC channel. Optional — omit when the app pools them itself. */
  dispose?: () => void;
}

export class BranchWorkspaces {
  private readonly open = new Map<string, OpenBranch>();
  private active: string;

  constructor(private readonly deps: BranchWorkspacesDeps) {
    this.active = deps.initial ?? DEFAULT_BRANCH;
  }

  /** The branch currently being worked on. */
  get branch(): string {
    return this.active;
  }

  /** The project these branches belong to. */
  get projectId(): string {
    return this.deps.projectId;
  }

  /** The workspace for the current branch, opening it on first use. */
  current(): Promise<WorkspaceFacade> {
    return this.on(this.active);
  }

  /**
   * The workspace for `branch`, opening it on first use and reusing it after — **without** changing which branch is
   * current. Use it to read or commit on another branch (a merge source, say) while the user stays where they are.
   */
  async on(branch: string): Promise<WorkspaceFacade> {
    if (!isValidBranchName(branch)) {
      throw new Error(`not a usable branch name: ${JSON.stringify(branch)}`);
    }
    const already = this.open.get(branch);
    if (already) return already.facade;

    const opened = await this.deps.openOn({
      projectId: this.deps.projectId,
      branch,
      slot: branchSlot(this.deps.projectId, branch),
    });
    // Re-check: an interleaved `on(branch)` may have opened the same branch while this one awaited. Keeping the
    // first and disposing the loser is what stops two live workspaces sharing one slot — the very collision the
    // per-branch slot exists to prevent.
    const raced = this.open.get(branch);
    if (raced) {
      opened.dispose?.();
      return raced.facade;
    }
    this.open.set(branch, opened);
    return opened.facade;
  }

  /**
   * Makes `branch` current and returns its workspace. Work on the branch being left is **parked, not lost** — it
   * stays in that workspace's own pending log and snapshot, and is there on the way back.
   */
  async switchTo(branch: string): Promise<WorkspaceFacade> {
    const facade = await this.on(branch);
    this.active = branch;
    return facade;
  }

  /** The branches this holds a workspace for, current first. */
  opened(): string[] {
    const others = [...this.open.keys()].filter((b) => b !== this.active);
    return this.open.has(this.active) ? [this.active, ...others] : others;
  }

  /**
   * The opened branches that have uncommitted local edits — what a UI badges so parked work is visible rather than
   * forgotten. Only opened branches are inspected; a branch never opened here has no local work by definition.
   */
  async unsyncedBranches(): Promise<string[]> {
    const dirty: string[] = [];
    for (const [branch, opened] of this.open) {
      if (await opened.facade.hasPending()) dirty.push(branch);
    }
    return dirty;
  }

  /**
   * Creates `name` on the server forked at the current branch's base, opens a workspace on it, and switches to it —
   * "branch from here and start working", which is the whole gesture an app's button performs.
   */
  async branchFromHere(name: string): Promise<{ created: BranchInfo; facade: WorkspaceFacade }> {
    const created = await (await this.current()).createBranch(name);
    return { created, facade: await this.switchTo(name) };
  }

  /**
   * Releases one branch's workspace, keeping its durable state — reopening it later recovers, exactly as a reload
   * does. Refuses to close the current branch, since the caller would be left with no workspace and no signal that
   * it happened; switch away first.
   */
  close(branch: string): void {
    if (branch === this.active) {
      throw new Error(`cannot close the current branch ${branch} — switch to another branch first`);
    }
    this.open.get(branch)?.dispose?.();
    this.open.delete(branch);
  }

  /** Releases every workspace held here, current included. Durable state is untouched. */
  closeAll(): void {
    for (const opened of this.open.values()) opened.dispose?.();
    this.open.clear();
  }
}
