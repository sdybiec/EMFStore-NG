import {
  AttachmentService,
  DEFAULT_BRANCH,
  MemoryBlobCache,
  MemoryPendingLogStore,
  MemoryWorkspaceStore,
  WORKSPACE_HOST_MUTATING_METHODS,
  WorkspaceClient,
  WorkspaceHost,
  createWorkspaceHostEngine,
  loopback,
  serveEngine,
  workspaceFacade,
  type BlobCache,
  type MergeCoreBundle,
  type PendingLogStore,
  type WorkspaceFacade,
  type WorkspaceStore,
} from "@vellum/client";
import { MemoryMergeCoreBundle } from "./memory-engine.js";
import { MemoryVellumServer } from "./memory-server.js";
import type { TestProject } from "./model.js";

export interface TestWorkspaceOptions {
  /** The project to open. Defaults to `"proj"`. */
  projectId?: string;
  /** The branch the workspace tracks. Defaults to {@link DEFAULT_BRANCH} — what a shared project lands on. */
  branch?: string;
  /** Seeds the server with this project state and checks it out. Mutually exclusive with an existing `server`. */
  initial?: TestProject;
  /** An existing server to attach to — pass one to give two workspaces the same backend. */
  server?: MemoryVellumServer;
  /** Reuse durable storage from an earlier workspace, to model a reload. See {@link TestWorkspace.reopen}. */
  storage?: TestWorkspaceStorage;
  /** Commit-log author. Defaults to `"testkit"`. */
  author?: string;
  /** Mints idempotency tokens; defaults to a deterministic counter so a failure message is reproducible. */
  newCommitToken?: () => string;
  /**
   * The engine to run. Defaults to {@link MemoryMergeCoreBundle}; override it to drive the workspace with a
   * deliberately broken engine, which is how the testkit's own drift test proves the contract can fail.
   */
  bundle?: MergeCoreBundle;
}

/** The durable side of a workspace — what survives a reload, and so what {@link TestWorkspace.reopen} carries over. */
export interface TestWorkspaceStorage {
  store: WorkspaceStore;
  pendingLog: PendingLogStore;
  /**
   * The attachment content cache. It belongs to the durable side because a `File` node in the pending log outlives a
   * reload while its bytes exist nowhere else yet — losing the cache here would model a browser that silently
   * corrupts unsynced attachments, and would let a broken app pass.
   */
  blobCache: BlobCache;
}

export interface TestWorkspace {
  /** The real {@link WorkspaceFacade} — the same class an app holds, over the same host and RPC protocol. */
  facade: WorkspaceFacade;
  /**
   * A real {@link AttachmentService} over this workspace and the server's blob store, sharing the durable
   * {@link TestWorkspaceStorage.blobCache} — so an attachment survives {@link reopen} exactly as it would a reload.
   */
  files: AttachmentService;
  /** The in-memory server behind it: seed state, commit as another user, assert on what arrived. */
  server: MemoryVellumServer;
  /** The project this workspace is open on. */
  projectId: string;
  /** The durable storage, for handing to {@link reopen}. */
  storage: TestWorkspaceStorage;
  /**
   * Models a reload: builds a **fresh** host, RPC channel and facade over the *same* durable storage and server, then
   * checks out — which recovers rather than re-fetches. This is the only way to test that uncommitted work survives,
   * and it is the scenario hand-rolled fakes cannot reach at all, because they keep their state in the fake.
   */
  reopen(): Promise<TestWorkspace>;
  /** Releases the RPC channel. Optional — nothing here holds a timer or a handle. */
  dispose(): void;
}

/**
 * Opens a workspace for a test: a real {@link WorkspaceFacade}, over the real `WorkspaceHost`, over the real
 * in-memory `WorkspaceStore` and `PendingLogStore`, over the real worker RPC protocol — with a `loopback` channel
 * instead of a `Worker`, {@link MemoryMergeCoreBundle} instead of the transpiled engine, and
 * {@link MemoryVellumServer} instead of a server.
 *
 * The substitution points are deliberately the two that a unit test cannot have: the J2CL bundle (which needs a Maven
 * build and a classic worker) and the network. **Everything between them is production code**, so the pending log,
 * the snapshot, the write lock, the commit token and the `checkout`-recover path all behave as they will in the
 * browser — and there is no second implementation of the verbs to drift out of step with the first.
 *
 * ```ts
 * const ws = await openTestWorkspace({ initial: project({ book: { title: "orig" } }) });
 * await ws.facade.edit([edit(await ws.facade.project(), "book", "title", "edited")]);
 * await ws.facade.commitWithRebase("my edit");
 * expect(attribute(ws.server.state("proj"), "book", "title")).toBe("edited");
 * ```
 */
export async function openTestWorkspace(options: TestWorkspaceOptions = {}): Promise<TestWorkspace> {
  const projectId = options.projectId ?? "proj";
  const branch = options.branch ?? DEFAULT_BRANCH;
  const server = options.server ?? new MemoryVellumServer();
  if (options.initial && !server.has(projectId)) {
    server.seedProject(projectId, options.initial);
  }
  if (!server.has(projectId)) {
    throw new Error(`no project ${projectId} on the server — pass \`initial\`, or seed it before opening`);
  }
  const storage: TestWorkspaceStorage = options.storage ?? {
    store: new MemoryWorkspaceStore(),
    pendingLog: new MemoryPendingLogStore(),
    blobCache: new MemoryBlobCache(),
  };

  const built = build(projectId, branch, server, storage, options);
  await built.facade.checkout(); // materializes from the server, or recovers durable state when `storage` was reused
  return built;

  function build(
    id: string,
    onBranch: string,
    backend: MemoryVellumServer,
    durable: TestWorkspaceStorage,
    opts: TestWorkspaceOptions,
  ): TestWorkspace {
    let tokens = 0;
    const host = new WorkspaceHost({
      bundle: opts.bundle ?? new MemoryMergeCoreBundle(),
      store: durable.store,
      pendingLog: durable.pendingLog,
      endpoint: backend,
      projectId: id,
      branch: onBranch,
      author: opts.author ?? "testkit",
      newCommitToken: opts.newCommitToken ?? (() => `token-${++tokens}`),
    });
    const [main, worker] = loopback();
    serveEngine(worker, createWorkspaceHostEngine(host), {
      mutatingMethods: WORKSPACE_HOST_MUTATING_METHODS,
      workspaceId: id,
    });
    const client = new WorkspaceClient(main);
    const facade = workspaceFacade(client);
    return {
      facade,
      files: new AttachmentService(facade, backend.blobs, { cache: durable.blobCache }),
      server: backend,
      projectId: id,
      storage: durable,
      reopen: () => openTestWorkspace({ ...opts, projectId: id, branch: onBranch, server: backend, storage: durable }),
      dispose: () => client.dispose(),
    };
  }
}
