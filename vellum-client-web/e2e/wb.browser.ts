import {
  connectMergeCoreWorker,
  workspaceFacade,
  VellumTransport,
  RepositoryEndpoint,
  workspaceWriteLockName,
  branchSlot,
} from "../dist/index.js";

/**
 * The browser side of the Tier-WB real-browser torture exercise (ADR 0015 phase 2; design note
 * `spa-offline-torture-test-harness.md`). Where the single-actor `live-loop.browser.ts` drives one worker, this exposes
 * generic **per-actor primitives** (`window.wb`) that the Node runner orchestrates across several workers, pages, and
 * browser contexts — so the same transpiled `WorkspaceHost` offline loop runs at Tier-WA scale but over the *real*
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
    const t = new VellumTransport({ baseUrl: serverUrl });
    t.setSession(sessionId);
    endpoint = new RepositoryEndpoint(t);
    return sessionId;
  },

  /** Create the project on the live server (main thread, so the browser stores stay clean for the worker checkout). */
  async share(projectId: string, branch: string, base: unknown) {
    const s = await endpoint!.share(projectId, base, { author: "wb", timestamp: null, message: "init" });
    return s.version;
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

  /** The optimistic-commit-with-rebase loop (as the Java `ClientActor` / Tier-WA `commitWithRebase`): on a stale-base
   *  `ConflictError` from the live server, update under `policy` then retry, until it commits or gives up. */
  async commitWithRebase(id: string, message: string, policy = "PreferLocal") {
    const ws = actors.get(id)!.ws;
    let lastError = "";
    for (let attempt = 0; attempt < 64; attempt++) {
      try {
        return await ws.commit(message);
      } catch (e) {
        lastError = e instanceof Error ? e.message : String(e);
        await ws.update(policy);
      }
    }
    throw new Error(`commit did not converge after 64 rebases (last: ${lastError})`);
  },

  /** Drain an actor to the server head with no pending (bounded), mirroring the Tier-WA drain step. */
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
