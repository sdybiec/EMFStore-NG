import {
  connectMergeCoreWorker,
  workspaceFacade,
  VellumTransport,
  RepositoryEndpoint,
  transportBlobs,
  Realtime,
  PresenceSession,
  AclGateway,
  workspaceWriteLockName,
  branchSlot,
} from "../dist/index.js";

/**
 * The browser side of the browser-storage torture exercise (ADR 0015 phase 2; design note
 * `spa-offline-torture-test-harness.md`). Where the single-actor `live-loop.browser.ts` drives one worker, this exposes
 * generic **per-actor primitives** (`window.wb`) that the Node runner orchestrates across several workers, pages, and
 * browser contexts — so the same transpiled `WorkspaceHost` offline loop runs at the engine-soak tier scale but over the *real*
 * browser substrate: OPFS pending logs, IndexedDB snapshots, Web Workers, the Web Locks single-writer, and a `fetch`
 * transport against a live Vellum server. Each actor is a worker + typed `WorkspaceFacade` registered under an id; the
 * runner calls these by id to run checkout → edit → commit-with-rebase → update and read back state.
 */

interface WorkerCfg {
  bundleScripts: string[];
  projectId: string;
  baseUrl: string;
  sessionId: string;
  branch: string;
}
interface OpenCfg {
  workerUrl: string;
  workerCfg: WorkerCfg;
}

const actors = new Map<string, { ws: any; worker: Worker }>();
let endpoint: RepositoryEndpoint | null = null;
let sessionId = "";
let serverUrl_ = "";
let presence: PresenceSession | null = null;
let presenceDiag: string[] = [];

const W = window as unknown as { wb: Record<string, (...args: any[]) => unknown> };

W.wb = {
  /** Authenticate once per page; build the main-thread `RepositoryEndpoint` used for `share`. */
  async login(serverUrl: string, username: string, password: string) {
    const r = await fetch(serverUrl + "/login", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ username, password }),
    });
    if (!r.ok) throw new Error(`login → ${r.status}`);
    sessionId = (await r.json()).sessionId;
    serverUrl_ = serverUrl;
    const t = new VellumTransport({ baseUrl: serverUrl_ });
    t.setSession(sessionId);
    endpoint = new RepositoryEndpoint(t);
    return sessionId;
  },

  /** Create the project on the live server (main thread, so the browser stores stay clean for the worker checkout). */
  async share(projectId: string, branch: string, base: unknown) {
    const s = await endpoint!.share(projectId, base, { author: "wb", timestamp: null, message: "init" });
    return s.version;
  },

  /**
   * Upload bytes as a content-addressed attachment, returning the address the server filed them under. The bytes
   * are derived from `seed` so two browser processes can produce byte-identical content independently — which is
   * what makes "the same content lands on one address" a claim about the addressing function rather than about a
   * value one process handed the other.
   */
  async attach(seed: string, size: number) {
    const bytes = new Uint8Array(size);
    for (let i = 0; i < size; i++) bytes[i] = (seed.charCodeAt(i % seed.length) + i) % 256;
    const t = new VellumTransport({ baseUrl: serverUrl_ });
    t.setSession(sessionId);
    return await transportBlobs(t).putBlob(bytes);
  },

  /** Fetch an attachment by address; returns its bytes as a plain array, or null when the server has no such blob. */
  async readAttachment(hash: string) {
    const t = new VellumTransport({ baseUrl: serverUrl_ });
    t.setSession(sessionId);
    const bytes = await transportBlobs(t).getBlob(hash);
    return bytes === null ? null : Array.from(bytes);
  },

  /** Grant another user a role on a project — presence is READ-gated, and a second identity needs WRITE to commit. */
  async grant(projectId: string, username: string, role: string) {
    const t = new VellumTransport({ baseUrl: serverUrl_ });
    t.setSession(sessionId);
    await new AclGateway(t).grant(projectId, username, role);
  },

  /**
   * Open this browser process's presence channel — a real WebSocket to the live server, independent of every other
   * process's. Snapshots are kept as they arrive; `presencePeers` reads the latest.
   */
  presenceOpen(projectId: string) {
    const t = new VellumTransport({ baseUrl: serverUrl_ });
    t.setSession(sessionId);
    presenceDiag = [];
    presence = PresenceSession.open(new Realtime(t), projectId, {
      onPeers: () => {},
      onStatus: (s) => presenceDiag.push("status:" + s),
      onError: (e) => presenceDiag.push("error:" + String((e as { message?: string })?.message ?? e)),
    });
  },

  /** What the presence socket reported — status transitions and errors. Diagnostic, not asserted. */
  presenceDiagnostics() {
    return presenceDiag;
  },

  /** Announce this process's editing position, making it a visible peer (the server lists only announced ones). */
  presenceAnnounce(node: string) {
    presence!.announce(node);
  },

  /** The latest peer snapshot this process holds, as plain data. */
  presencePeers() {
    return presence!.peers().map((p) => ({ user: p.user, node: p.node }));
  },

  /** Withdraw and tear down this process's presence channel. */
  presenceClose() {
    presence!.close();
    presence = null;
  },

  /** Open an actor: a real Web Worker running the transpiled engine over the real OPFS + IndexedDB stores + fetch. */
  async open(id: string, cfg: OpenCfg) {
    const worker = new Worker(cfg.workerUrl);
    const ws = workspaceFacade(await connectMergeCoreWorker(worker, cfg.workerCfg));
    actors.set(id, { ws, worker });
  },

  /** Like `open`, but never throws: returns `{ ok }` and, on failure, the error's `name` + `message` — so the runner
   *  can assert the *typed* single-writer rejection (a second live worker on one workspace). Cleans up the dead worker. */
  async openCatch(id: string, cfg: OpenCfg) {
    const worker = new Worker(cfg.workerUrl);
    try {
      const ws = workspaceFacade(await connectMergeCoreWorker(worker, cfg.workerCfg));
      actors.set(id, { ws, worker });
      return { ok: true };
    } catch (e) {
      worker.terminate();
      return { ok: false, name: e instanceof Error ? e.name : undefined, message: e instanceof Error ? e.message : String(e) };
    }
  },

  checkout: (id: string) => actors.get(id)!.ws.checkout(),
  edit: (id: string, ops: unknown[]) => actors.get(id)!.ws.edit(ops),
  createBranch: (id: string, name: string, from?: string) => actors.get(id)!.ws.createBranch(name, from),
  branches: (id: string) => actors.get(id)!.ws.branches(),
  mergeFrom: (id: string, branch: string, policy = "PreferLocal", message?: string) =>
    actors.get(id)!.ws.mergeFrom(branch, policy, message),
  commit: (id: string, message: string) => actors.get(id)!.ws.commit(message),
  update: (id: string, policy: string) => actors.get(id)!.ws.update(policy),
  project: (id: string) => actors.get(id)!.ws.project(),
  pending: (id: string) => actors.get(id)!.ws.pending(),
  baseVersion: (id: string) => actors.get(id)!.ws.baseVersion(),

  /**
   * The optimistic-commit-with-rebase push, over the live server.
   *
   * Delegates to `WorkspaceFacade.commitWithRebase` rather than hand-rolling the loop, which is what this did and
   * is exactly the shape `RebaseLoopsWaitTest` exists to catch: sixty-four immediate retries with no wait, in a
   * harness whose whole purpose is to run several actors at one project. It caught two further defects the SDK
   * verb does not have — every failure was retried, not only a conflict, so a network fault or a validation error
   * spun the loop too; and a hard conflict was retried forever instead of being reported.
   *
   * Unwrapped to the commit outcome because the runner asserts on `.status` / `.version`.
   */
  async commitWithRebase(id: string, message: string, policy = "PreferLocal") {
    const out = await actors.get(id)!.ws.commitWithRebase(message, policy);
    if (out.phase !== "commit") {
      throw new Error(`commit-with-rebase stopped on a hard conflict: ${JSON.stringify(out.update)}`);
    }
    return out.commit;
  },

  /** Drain an actor to the server head with no pending (bounded), mirroring the engine-soak tier drain step. */
  async drain(id: string, policy = "PreferLocal") {
    const ws = actors.get(id)!.ws;
    for (let i = 0; i < 32; i++) {
      const before = await ws.baseVersion();
      await ws.update(policy);
      if (((await ws.pending()) as unknown[]).length > 0) await W.wb.commitWithRebase(id, "drain", policy);
      const after = await ws.baseVersion();
      const stillPending = (await ws.pending()) as unknown[];
      if (before === after && stillPending.length === 0) return;
    }
  },

  terminate(id: string) {
    const a = actors.get(id);
    if (a) {
      a.worker.terminate();
      actors.delete(id);
    }
  },

  /** The Web-Lock name that serializes writers of a workspace — asserted equal across two tabs of one workspace. */
  lockName: (projectId: string) => workspaceWriteLockName(projectId),

  /** The storage slot a project/branch pair occupies — two branches of one project must not share one. */
  slotName: (projectId: string, branch: string) => branchSlot(projectId, branch),

  /** Probe whether the workspace's exclusive writer lock is currently held (a tab holding it ⇒ `false` here). */
  async lockAvailable(projectId: string) {
    const locks = (navigator as unknown as { locks?: { request: (n: string, o: unknown, cb: (l: unknown) => unknown) => Promise<unknown> } }).locks;
    if (!locks) return null;
    return locks.request(workspaceWriteLockName(projectId), { mode: "exclusive", ifAvailable: true }, (lock: unknown) => lock !== null);
  },
};
