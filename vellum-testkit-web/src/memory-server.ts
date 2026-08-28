import { ConflictError, type CommitReceipt } from "@vellum/client";
import type { ChangePackageBody, SyncEndpoint, WireLog } from "@vellum/client";
import { MemoryBlobStore } from "./blobs.js";
import { applyAll, copy, project as buildProject, type TestProject } from "./model.js";

/** One committed version: the state it produced, and the operations that got there from its predecessor. */
export interface MemoryVersion {
  version: string;
  state: TestProject;
  operations: unknown[];
  log: WireLog;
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
  private readonly projects = new Map<string, MemoryVersion[]>();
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
    this.projects.set(projectId, [{ version, state: copy(state), operations: [], log: log("seed") }]);
    return version;
  }

  /**
   * Commits `operations` as some other client would — the way a test creates work for its own client to pull in.
   * Unlike {@link commit} this takes no expected base: it is not modelling a racing client, it *is* the other client
   * having already won. Returns the new head version.
   */
  commitAs(projectId: string, operations: readonly unknown[], message = "remote edit", author = "someone-else"): string {
    const history = this.history(projectId);
    const head = history[history.length - 1]!;
    const entry = {
      version: this.versionFor(history.length + 1),
      state: applyAll(head.state, operations),
      operations: copy([...operations]),
      log: log(message, author),
    };
    history.push(entry);
    this.commits.push({ projectId, version: entry.version, operations: entry.operations, log: entry.log });
    return entry.version;
  }

  /** The current head version of a project. */
  head(projectId: string): string {
    const history = this.history(projectId);
    return history[history.length - 1]!.version;
  }

  /** The committed state at head, or at `version` when given. */
  state(projectId: string, version?: string): TestProject {
    const history = this.history(projectId);
    const entry = version === undefined ? history[history.length - 1] : history.find((v) => v.version === version);
    if (!entry) throw new Error(`no version ${version} of ${projectId}`);
    return copy(entry.state);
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

  async headOf(projectId: string, _branch: string): Promise<string> {
    return this.head(projectId);
  }

  async getChanges(projectId: string, from: string, to: string): Promise<unknown> {
    const history = this.history(projectId);
    const start = history.findIndex((v) => v.version === from);
    const end = history.findIndex((v) => v.version === to);
    if (start < 0 || end < 0) throw new Error(`unknown span ${from}..${to} of ${projectId}`);
    return history.slice(start + 1, end + 1).flatMap((v) => copy(v.operations));
  }

  async checkout(projectId: string, _branch: string): Promise<{ project: unknown; version: string }> {
    return { project: this.state(projectId), version: this.head(projectId) };
  }

  async checkoutVersion(projectId: string, version: string): Promise<{ project: unknown; version: string }> {
    return { project: this.state(projectId, version), version };
  }

  async share(projectId: string, initial: unknown, _log: WireLog): Promise<{ version: string }> {
    return { version: this.seedProject(projectId, initial as TestProject) };
  }

  async commit(
    projectId: string,
    _branch: string,
    expectedBase: string,
    changePackage: ChangePackageBody,
    _log: WireLog,
    options?: { idempotencyKey?: string },
  ): Promise<CommitReceipt> {
    // Exactly-once first: a key the server has already honoured returns its original receipt, before any base check.
    // Order matters — a retry after a lost acknowledgement arrives with a base the server has itself moved past, so
    // checking the base first would reject the very commit that already succeeded.
    const key = options?.idempotencyKey;
    if (key !== undefined && this.receipts.has(key)) {
      return this.receipts.get(key)!;
    }
    const history = this.history(projectId);
    const head = history[history.length - 1]!;
    if (expectedBase !== head.version) {
      throw new ConflictError(`stale base ${expectedBase}; head is ${head.version}`, 409);
    }
    const operations = (changePackage.operations as unknown[] | undefined) ?? [];
    const entry = {
      version: this.versionFor(history.length + 1),
      state: applyAll(head.state, operations),
      operations: copy(operations),
      log: changePackage.logMessage,
    };
    history.push(entry);
    this.commits.push({ projectId, version: entry.version, operations: entry.operations, log: entry.log });
    const receipt: CommitReceipt = { version: entry.version, branch: "main", sequence: history.length };
    if (key !== undefined) this.receipts.set(key, receipt);
    return receipt;
  }

  private history(projectId: string): MemoryVersion[] {
    const history = this.projects.get(projectId);
    if (!history) throw new Error(`no such project: ${projectId}`);
    return history;
  }
}

/** A commit log entry in the wire shape. */
function log(message: string, author = "testkit"): WireLog {
  return { author, timestamp: null, message };
}
