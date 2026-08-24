import { connectMergeCoreWorker } from "../dist/index.js";

/**
 * The browser side of the real-browser + live-server exercise (ADR 0015 phase 2). It runs inside real Chromium,
 * bundled to an IIFE and served from the harness's single origin. It drives the full offline-first loop against the
 * *real* Vellum server — login + share over `fetch`, then a J2CL-transpiled `WorkspaceHost` in a real Web Worker over
 * the real `OpfsPendingLogStore` (an OPFS sync handle, worker-only) + `IndexedDbWorkspaceStore` + `fetch`
 * `RepositoryEndpoint` — and returns the results for the harness to assert. This is the one exercise the Node harnesses
 * can't do: the transpiled engine in a browser JS engine, over real browser storage, committing to a live server.
 */

const BASE = {
  elements: [
    {
      id: "book",
      type: "Book",
      attributes: { title: { k: "s", v: "orig" } },
      references: {},
      maps: {},
      featureMaps: {},
      multiAttributes: {},
    },
  ],
};
const titleOp = (v: string) => ({
  op: "attribute",
  element: "book",
  feature: "title",
  oldValue: { k: "s", v: "orig" },
  newValue: { k: "s", v },
});

interface LoopConfig {
  serverUrl: string;
  username: string;
  password: string;
  projectId: string;
  branch: string;
  workerUrl: string;
  bundleScripts: string[];
}

async function post(url: string, body: unknown, session?: string): Promise<any> {
  const headers: Record<string, string> = { "content-type": "application/json" };
  if (session) headers["X-Session-Id"] = session;
  const r = await fetch(url, { method: "POST", headers, body: JSON.stringify(body) });
  if (!r.ok) throw new Error(`POST ${url} → ${r.status} ${await r.text()}`);
  return r.json();
}
async function get(url: string, session: string): Promise<any> {
  const r = await fetch(url, { headers: { "X-Session-Id": session } });
  if (!r.ok) throw new Error(`GET ${url} → ${r.status} ${await r.text()}`);
  return r.json();
}

(window as unknown as { liveLoop: (cfg: LoopConfig) => Promise<unknown> }).liveLoop = async (cfg) => {
  // 1. Authenticate + create the project on the live server (main thread, plain fetch).
  const { sessionId } = await post(cfg.serverUrl + "/login", { username: cfg.username, password: cfg.password });
  const share = await post(
    cfg.serverUrl + `/projects/${cfg.projectId}/share?branch=${cfg.branch}`,
    { initial: BASE, log: { author: "e2e", timestamp: null, message: "init" } },
    sessionId,
  );
  const baseVersion = share.version;

  // 2. Open the transpiled engine in a real Web Worker over the real OPFS + IndexedDB stores + fetch transport.
  const workerCfg = {
    bundleScripts: cfg.bundleScripts,
    projectId: cfg.projectId,
    baseUrl: cfg.serverUrl,
    sessionId,
    branch: cfg.branch,
  };
  const worker = new Worker(cfg.workerUrl);
  const client = await connectMergeCoreWorker(worker, workerCfg);

  // 3. Offline edit → commit to the live server (the transpiled WireCodec envelope the server accepts).
  await client.call("open", BASE, baseVersion);
  await client.call("record", [titleOp("edited")]);
  const commit = await client.call("commit", "offline edit");
  const head = await get(cfg.serverUrl + `/projects/${cfg.projectId}/head?branch=${cfg.branch}`, sessionId);
  const update = await client.call("update", "PreferLocal"); // at head now → UP_TO_DATE

  // 4. Crash recovery: an uncommitted edit must survive a worker restart over the same OPFS + IndexedDB.
  await client.call("record", [titleOp("uncommitted")]);
  const pendingBefore = await client.call("pending");
  worker.terminate();

  const worker2 = new Worker(cfg.workerUrl);
  const client2 = await connectMergeCoreWorker(worker2, workerCfg);
  await client2.call("open"); // recover from the persisted snapshot + pending log
  const pendingAfter = await client2.call("pending");
  const baseAfter = await client2.call("baseVersion");
  const projectAfter = await client2.call("project");
  worker2.terminate();

  return { baseVersion, commit, head, update, pendingBefore, pendingAfter, baseAfter, projectAfter };
};
