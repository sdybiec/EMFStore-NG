import { ConflictError, DEFAULT_BRANCH, LockUnavailableError, VellumError, type CommitReceipt } from "@vellum/client";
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
  /**
   * The identity this handle commits and locks under — the fake's stand-in for the authenticated username the real
   * server derives an owner from. Only contention cares: {@link MemoryVellumServer.asClient} makes a second one.
   */
  identity?: string;
}

/**
 * A **second client** of a running {@link MemoryVellumServer}, under a different identity — the three verbs a
 * contention scenario needs from someone who is not the client under test. {@link MemoryVellumServer.asClient} makes
 * one; the live tier's counterpart is a second logged-in user.
 */
export interface MemoryContender {
  acquireLock(projectId: string): Promise<string>;
  releaseLock(projectId: string, token: string): Promise<void>;
  commit(
    projectId: string,
    branch: string,
    expectedBase: string,
    changePackage: ChangePackageBody,
    log: WireLog,
    options?: { idempotencyKey?: string; mergedFrom?: string },
  ): Promise<CommitReceipt>;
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
 *
 * <p><b>Why it reaches past {@link SyncEndpoint}.</b> `SyncEndpoint` is the slice `WorkspaceHost` drives; the seam the
 * browser client actually presents to a server is wider, and {@link ENDPOINT_CONTRACT} holds both implementations to
 * the wider one. So this fake also carries the NDJSON {@link commitStream} and the `sync` lock verbs, which
 * `RepositoryEndpoint` has and nothing had yet exercised on both sides. The direction matters: a double that
 * implements *more* than the real thing hides the seam, but a double that implements *less* leaves whole verbs with
 * only one implementation to disagree with — which is how `history` went missing.
 *
 * <p><b>Rejections are typed the way the transport types them.</b> Every refusal below throws the `@vellum/client`
 * class the real transport maps that status to, with the same status: `ConflictError` (409) for a stale base, a held
 * lock, a duplicate branch name or a re-shared project; a plain `VellumError` (400) for a branch, version or span
 * that does not resolve. Both statuses were read off a live server rather than assumed — the guesses were wrong
 * twice. This matters beyond tidiness: an app that branches on the error type behaved differently against this
 * double than in production for as long as the double threw bare `Error`s, which is the same divergence class the
 * contract exists to catch.
 *
 * <p>The one deliberate difference: an **unknown project** stays a bare `Error` here. The live server answers 403,
 * because the route is ACL-guarded and telling an unauthorized caller that a project does not exist would leak its
 * existence. This fake has no access control to express that with, so the contract does not cover the case rather
 * than have the double assert an authorization outcome it cannot model.
 */
export class MemoryVellumServer implements SyncEndpoint {
  /** Every version of a project, in commit order across all branches — the version store, not one branch's history. */
  private readonly projects = new Map<string, MemoryVersion[]>();
  /** project → branch name → that branch's head version. A branch is a *pointer*; the versions live above. */
  private readonly branchHeads = new Map<string, Map<string, string>>();
  /** Idempotency key → the receipt its commit produced, so a retry returns the original rather than committing again. */
  private readonly receipts = new Map<string, CommitReceipt>();
  /** project → the held `sync` lease: who holds it, and the token they must present to release it (spec §7.3). */
  private readonly locks = new Map<string, { owner: string; token: string }>();
  private lockCounter = 0;
  private readonly versionFor: (sequence: number) => string;
  /** The identity this handle acts under. See {@link MemoryServerOptions.identity}. */
  private readonly identity: string;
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
    this.identity = options.identity ?? "testkit";
  }

  /**
   * A second client of **this** server under `owner` — the same state, a different identity. Contention is the only
   * thing that needs it, and it is the only thing this fake cannot express with one handle: the real server derives a
   * lock's owner from the authenticated session, so "someone else holds it" requires someone else.
   */
  asClient(owner: string): MemoryContender {
    return {
      acquireLock: async (projectId) => this.lockAs(projectId, owner),
      releaseLock: async (projectId, token) => this.unlock(projectId, token),
      commit: async (projectId, branch, expectedBase, changePackage, log, options) =>
        this.commitUnder(owner, projectId, branch, expectedBase, changePackage, log, options),
    };
  }

  /** Seeds a project at its first version, from a compact literal (see {@link buildProject}). Returns that version. */
  seed(projectId: string, elements: Record<string, Record<string, string>>): string {
    return this.seedProject(projectId, buildProject(elements));
  }

  /** Seeds a project at its first version from an explicit state. Returns that version. */
  seedProject(projectId: string, state: TestProject): string {
    if (this.projects.has(projectId)) throw new ConflictError(`project already shared: ${projectId}`, 409);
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
    if (heads.has(name)) throw new ConflictError(`branch already exists: ${name}`, 409);
    const head = from ?? this.head(projectId);
    if (!this.versionsOf(projectId).some((v) => v.version === head)) {
      throw new VellumError(`no such version: ${head} in ${projectId}`, 400);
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
    if (!found) throw new VellumError(`no such version: ${version} in ${projectId}`, 400);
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
    if (head === undefined) throw new VellumError(`no such branch: ${branch} in ${projectId}`, 400);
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
      if (cursor === null && from !== to) throw new VellumError(`${from} is not an ancestor of ${to}`, 400);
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
    log: WireLog,
    options?: { idempotencyKey?: string; mergedFrom?: string },
  ): Promise<CommitReceipt> {
    return this.commitUnder(this.identity, projectId, branch, expectedBase, changePackage, log, options);
  }

  /**
   * The **streaming** commit (`POST /commit-stream`): the same commit, differently encoded — one NDJSON header line
   * and one line per operation instead of a single JSON body.
   *
   * <p>Delegating to {@link commit} is the whole claim being made, and it is deliberately the only claim: the encoding
   * itself is the real client's business, and the only binding that can prove an NDJSON body parses is the live one.
   * What the fake is here to pin is that the *outcome* does not depend on which encoding a client picked — same head
   * advance, same stale-base refusal, same idempotency key — so a client that streams above a size threshold behaves
   * identically to one that does not.
   */
  async commitStream(
    projectId: string,
    branch: string,
    expectedBase: string,
    operations: readonly unknown[],
    log: WireLog,
    options?: { idempotencyKey?: string; mergedFrom?: string },
  ): Promise<CommitReceipt> {
    return this.commit(projectId, branch, expectedBase, { operations: [...operations], logMessage: log }, log, options);
  }

  /** Acquires the project's `sync` lock under this handle's identity; returns the token {@link releaseLock} needs. */
  async acquireLock(projectId: string): Promise<string> {
    return this.lockAs(projectId, this.identity);
  }

  /** Releases a `sync` lock. Like the server's `LockManager`, a token that is not the held one is a no-op. */
  async releaseLock(projectId: string, token: string): Promise<void> {
    this.unlock(projectId, token);
  }

  /**
   * Grants the lease to `owner`, or refuses when someone else holds it — the server's `InMemoryLockStore.tryAcquire`
   * minus the lease clock (nothing in a test outlives a 30-second lease, so an expiry path here would be a branch no
   * check could reach). Re-acquiring one you already hold is a **renewal**, not a deadlock: it mints a fresh token.
   */
  private lockAs(projectId: string, owner: string): string {
    const held = this.locks.get(projectId);
    if (held && held.owner !== owner) {
      throw new LockUnavailableError(`the sync lock on ${projectId} is held by ${held.owner}`, 423);
    }
    const token = `lock-${++this.lockCounter}`;
    this.locks.set(projectId, { owner, token });
    return token;
  }

  private unlock(projectId: string, token: string): void {
    if (this.locks.get(projectId)?.token === token) this.locks.delete(projectId);
  }

  /**
   * The commit, under an explicit owner. The three guards run in the order `RepositoryService.commit` runs them —
   * idempotency token, then sync lock, then expected base — and the order is load-bearing at both ends: a retry after
   * a lost acknowledgement arrives with a base the server has itself moved past, so checking the base first would
   * reject the very commit that already succeeded.
   */
  private commitUnder(
    owner: string,
    projectId: string,
    branch: string,
    expectedBase: string,
    changePackage: ChangePackageBody,
    _log: WireLog,
    options?: { idempotencyKey?: string; mergedFrom?: string },
  ): CommitReceipt {
    const key = options?.idempotencyKey;
    if (key !== undefined && this.receipts.has(key)) {
      return this.receipts.get(key)!;
    }
    const held = this.locks.get(projectId);
    if (held && held.owner !== owner) {
      // 409, not the 423 an `acquireLock` contention raises: the server maps a lock-blocked commit to
      // `CommitRejectedException.locked`, so a client sees the same kind it sees for a stale base — retry after
      // reconciling — rather than a lock error it never asked for a lock to get.
      throw new ConflictError(`commit refused: the sync lock on ${projectId} is held by ${held.owner}`, 409);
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
