import { ConflictError, DEFAULT_BRANCH, type CommitReceipt } from "@vellum/client";
import type { ChangePackageBody, SyncEndpoint, WireLog } from "@vellum/client";
import { MemoryBlobStore } from "./blobs.js";
import { applyAll, copy, project as buildProject, type TestProject } from "./model.js";

/** One committed version: the state it produced, and the operations that got there from its predecessor. */
export interface MemoryVersion {
  version: string;
  state: TestProject;
  operations: unknown[];
  log: WireLog;
  /** The branch this version was committed onto. */
  branch: string;
  /** The first parent — the branch head this landed on — or null at the project root. */
  previous: string | null;
  /** The second parent when this is a merge commit: the tip of the branch that was merged in (spec §6). */
  mergedFrom: string | null;
}

export interface MemoryServerOptions {
  /** Versions are `v1`, `v2`, … by default; override to make ids recognizable in a failure message. */
  versionFor?: (sequence: number) => string;
}

/**
 * An in-memory Vellum server for the offline sync loop — the {@link SyncEndpoint} the workspace host drives, with the
 * three behaviours a test actually needs to reach and cannot fake convincingly by hand:
 *
 * 1. **A stale commit is rejected**, with the `ConflictError` the real transport raises on HTTP 409 — the trigger for
 *    the whole `commitWithRebase` recovery path.
 * 2. **An idempotency key de-duplicates** (spec §14.3): a retry carrying the key of a commit the server already
 *    accepted returns that same version and does not advance the head. Without this, a test cannot tell a correct
 *    lost-acknowledgement recovery from a double-apply.
 * 3. **Someone else can commit** — {@link commitAs} — which is how a test produces an incoming span at all, and so
 *    the entry point to every update, conflict and auto-update scenario.
 *
 * It stores whole states per version and derives a span by concatenating the operations between two of them, which is
 * enough for the attribute model {@link MemoryMergeCoreBundle} understands.
 */
export class MemoryVellumServer implements SyncEndpoint {
  /** Every version of a project, in commit order across all branches — the version store, not one branch's history. */
  private readonly projects = new Map<string, MemoryVersion[]>();
  /** project → branch name → that branch's head version. A branch is a *pointer*; the versions live above. */
  private readonly branchHeads = new Map<string, Map<string, string>>();
  /** Idempotency key → the receipt its commit produced, so a retry returns the original rather than committing again. */
  private readonly receipts = new Map<string, CommitReceipt>();
  private readonly versionFor: (sequence: number) => string;
  /** Every commit the server accepted, oldest first — the assertion surface for "did this actually reach the server?". */
  readonly commits: Array<{ projectId: string; version: string; operations: unknown[]; log: WireLog }> = [];
  /**
   * The blob store behind `POST /blobs` and `GET /blobs/{hash}` — the content side of a file attachment, which
   * travels *outside* the version history. That separation is the whole reason attachments have their own failure
   * mode, so the store is a peer of the history here rather than part of it.
   */
  readonly blobs = new MemoryBlobStore();

  constructor(options: MemoryServerOptions = {}) {
    this.versionFor = options.versionFor ?? ((sequence) => `v${sequence}`);
  }

  /** Seeds a project at its first version, from a compact literal (see {@link buildProject}). Returns that version. */
  seed(projectId: string, elements: Record<string, Record<string, string>>): string {
    return this.seedProject(projectId, buildProject(elements));
  }

  /** Seeds a project at its first version from an explicit state. Returns that version. */
  seedProject(projectId: string, state: TestProject): string {
    if (this.projects.has(projectId)) throw new Error(`project already exists: ${projectId}`);
    const version = this.versionFor(1);
    this.projects.set(projectId, [
      { version, state: copy(state), operations: [], log: log("seed"), branch: DEFAULT_BRANCH, previous: null, mergedFrom: null },
    ]);
    this.branchHeads.set(projectId, new Map([[DEFAULT_BRANCH, version]]));
    return version;
  }

  /**
   * Creates a branch at `from` (defaulting to the default branch's head) and returns its head — which *is* the fork
   * point, because a new branch carries no commits of its own until something is committed onto it.
   */
  seedBranch(projectId: string, name: string, from?: string): { name: string; head: string } {
    const heads = this.headsOf(projectId);
    if (heads.has(name)) throw new Error(`branch already exists: ${name}`);
    const head = from ?? this.head(projectId);
    if (!this.versionsOf(projectId).some((v) => v.version === head)) {
      throw new Error(`cannot branch ${name} from unknown version ${head}`);
    }
    heads.set(name, head);
    return { name, head };
  }

  /** Creates a branch as the {@link SyncEndpoint} — the async face of {@link seedBranch}, which arranges one directly. */
  async createBranch(projectId: string, name: string, from?: string): Promise<{ name: string; head: string }> {
    return this.seedBranch(projectId, name, from);
  }

  /** The project's branches and their heads. */
  branchList(projectId: string): Array<{ name: string; head: string }> {
    return [...this.headsOf(projectId)].map(([name, head]) => ({ name, head }));
  }

  /** The version record for `version`, for asserting on the graph — notably `mergedFrom` after a merge. */
  version(projectId: string, version: string): MemoryVersion {
    const found = this.versionsOf(projectId).find((v) => v.version === version);
    if (!found) throw new Error(`no version ${version} of ${projectId}`);
    return found;
  }

  /**
   * Commits `operations` as some other client would — the way a test creates work for its own client to pull in.
   * Unlike {@link commit} this takes no expected base: it is not modelling a racing client, it *is* the other client
   * having already won. Returns the new head version.
   */
  commitAs(
    projectId: string,
    operations: readonly unknown[],
    message = "remote edit",
    author = "someone-else",
    branch = DEFAULT_BRANCH,
  ): string {
    return this.append(projectId, branch, operations, log(message, author), null).version;
  }

  /** The head version of a project's default branch, or of `branch` when given. */
  head(projectId: string, branch = DEFAULT_BRANCH): string {
    const head = this.headsOf(projectId).get(branch);
    if (head === undefined) throw new Error(`no such branch: ${branch} of ${projectId}`);
    return head;
  }

  /** The committed state at the default branch's head, or at `version` when given. */
  state(projectId: string, version?: string): TestProject {
    return copy(this.version(projectId, version ?? this.head(projectId)).state);
  }

  /** The committed state at a branch's head. */
  stateOf(projectId: string, branch: string): TestProject {
    return copy(this.version(projectId, this.head(projectId, branch)).state);
  }

  /**
   * Appends a version onto `branch`. `mergedFrom` makes it a merge commit — the one thing that gives a version a
   * second parent, and so the only way a cross-branch merge edge enters the graph.
   */
  private append(
    projectId: string,
    branch: string,
    operations: readonly unknown[],
    logMessage: WireLog,
    mergedFrom: string | null,
  ): MemoryVersion {
    const history = this.versionsOf(projectId);
    const previous = this.head(projectId, branch);
    const entry: MemoryVersion = {
      version: this.versionFor(history.length + 1),
      state: applyAll(this.version(projectId, previous).state, operations),
      operations: copy([...operations]),
      log: logMessage,
      branch,
      previous,
      mergedFrom,
    };
    history.push(entry);
    this.headsOf(projectId).set(branch, entry.version);
    this.commits.push({ projectId, version: entry.version, operations: entry.operations, log: entry.log });
    return entry;
  }

  private headsOf(projectId: string): Map<string, string> {
    const heads = this.branchHeads.get(projectId);
    if (!heads) throw new Error(`no such project: ${projectId}`);
    return heads;
  }

  /** Whether this project exists on the server. */
  has(projectId: string): boolean {
    return this.projects.has(projectId);
  }

  /** Every project id, in creation order — what a catalog read would return. */
  projectIds(): string[] {
    return [...this.projects.keys()];
  }

  // --- SyncEndpoint ------------------------------------------------------------------------------------------------

  async headOf(projectId: string, branch: string): Promise<string> {
    return this.head(projectId, branch);
  }

  async getChanges(projectId: string, from: string, to: string): Promise<unknown> {
    // Walk back through first parents, as the server does — which is why a fork point (on both chains) works as
    // `from` for either branch, and why a version on an unrelated branch is reported rather than silently empty.
    const span: unknown[] = [];
    for (let cursor: string | null = to; cursor !== null && cursor !== from; ) {
      const entry = this.version(projectId, cursor);
      span.unshift(...copy(entry.operations));
      cursor = entry.previous;
      if (cursor === null && from !== to) throw new Error(`unknown span ${from}..${to} of ${projectId}`);
    }
    return span;
  }

  /** A branch's first-parent chain, root first — the shape `GET /history` returns and `mergeBase` intersects. */
  async history(projectId: string, branch: string): Promise<Array<{ id: string; previous?: string }>> {
    const chain: Array<{ id: string; previous?: string }> = [];
    for (let cursor: string | null = this.head(projectId, branch); cursor !== null; ) {
      const entry = this.version(projectId, cursor);
      chain.unshift(entry.previous === null ? { id: entry.version } : { id: entry.version, previous: entry.previous });
      cursor = entry.previous;
    }
    return chain;
  }

  async branches(projectId: string): Promise<Array<{ name: string; head: string }>> {
    return this.branchList(projectId);
  }

  async checkout(projectId: string, branch: string): Promise<{ project: unknown; version: string }> {
    return { project: this.stateOf(projectId, branch), version: this.head(projectId, branch) };
  }

  async checkoutVersion(projectId: string, version: string): Promise<{ project: unknown; version: string }> {
    return { project: this.state(projectId, version), version };
  }

  async share(projectId: string, initial: unknown, _log: WireLog): Promise<{ version: string }> {
    return { version: this.seedProject(projectId, initial as TestProject) };
  }

  async commit(
    projectId: string,
    branch: string,
    expectedBase: string,
    changePackage: ChangePackageBody,
    _log: WireLog,
    options?: { idempotencyKey?: string; mergedFrom?: string },
  ): Promise<CommitReceipt> {
    // Exactly-once first: a key the server has already honoured returns its original receipt, before any base check.
    // Order matters — a retry after a lost acknowledgement arrives with a base the server has itself moved past, so
    // checking the base first would reject the very commit that already succeeded.
    const key = options?.idempotencyKey;
    if (key !== undefined && this.receipts.has(key)) {
      return this.receipts.get(key)!;
    }
    const head = this.head(projectId, branch);
    if (expectedBase !== head) {
      // A merge commit is refused on a stale base exactly like any other commit — that is the point of it riding the
      // ordinary commit path, and a fake that exempted merges would hide a real client bug.
      throw new ConflictError(`stale base ${expectedBase}; head is ${head}`, 409);
    }
    const operations = (changePackage.operations as unknown[] | undefined) ?? [];
    const entry = this.append(projectId, branch, operations, changePackage.logMessage, options?.mergedFrom ?? null);
    const receipt: CommitReceipt = {
      version: entry.version,
      branch,
      sequence: this.versionsOf(projectId).length,
    };
    if (key !== undefined) this.receipts.set(key, receipt);
    return receipt;
  }

  /** Every version of a project, across all branches. Named for what it is — a store, not one branch's history. */
  private versionsOf(projectId: string): MemoryVersion[] {
    const versions = this.projects.get(projectId);
    if (!versions) throw new Error(`no such project: ${projectId}`);
    return versions;
  }
}

/** A commit log entry in the wire shape. */
function log(message: string, author = "testkit"): WireLog {
  return { author, timestamp: null, message };
}
