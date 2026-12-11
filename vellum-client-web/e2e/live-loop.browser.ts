import { connectMergeCoreWorker, workspaceFacade, VellumTransport, RepositoryEndpoint } from "../dist/index.js";

/**
 * The browser side of the real-browser + live-server exercise (ADR 0015 phase 2). It runs inside real Chromium,
 * bundled to an IIFE and served from the harness's single origin. It drives the full offline-first loop against the
 * *real* Vellum server through the typed `WorkspaceFacade` — login + share over `fetch`, then a J2CL-transpiled
 * `WorkspaceHost` in a real Web Worker over the real `OpfsPendingLogStore` (an OPFS sync handle, worker-only) +
 * `IndexedDbWorkspaceStore` + `fetch` `RepositoryEndpoint` — and returns the results for the harness to assert. This is
 * the one exercise the Node harnesses can't do: the transpiled engine in a browser JS engine, over real browser
 * storage, checking out + committing to a live server.
 *
 * The workspace is opened with **`checkout`** (not a hand-fed base): the engine fetches the server's materialized state
 * via `GET /projects/{id}/checkout`, so the whole loop — checkout → edit → commit → update, and a checkout-recover
 * across a worker restart — runs against the live server with the browser never being handed the base out of band. A
 * final step forces the **NDJSON streaming-commit** path (`POST /commit-stream`) against the live server, proving it
 * accepts the browser's raw newline-delimited commit body (the one thing a fake-fetch unit test cannot). Two closing
 * steps prove exactly-once recovery against the live server: an idempotency-key retry the server de-duplicates, and the
 * **commit-first `commitWithRebase`** loop driven from a genuinely stale base through a real HTTP 409 → reconcile →
 * retry (spec §7.1) — the live counterpart to the deterministic the engine-soak tier proof.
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
  // 1. Authenticate (plain fetch), then create the project on the live server through the typed
  //    `RepositoryEndpoint.share` (main thread — so the browser stores stay clean for the worker `checkout` below).
  const { sessionId } = await post(cfg.serverUrl + "/login", { username: cfg.username, password: cfg.password });
  const transport = new VellumTransport({ baseUrl: cfg.serverUrl });
  transport.setSession(sessionId);
  const endpoint = new RepositoryEndpoint(transport);
  const share = await endpoint.share(cfg.projectId, BASE, {
    author: "e2e",
    timestamp: null,
    message: "init",
  });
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
  const ws = workspaceFacade(await connectMergeCoreWorker(worker, workerCfg));

  // 3. Checkout from the live server (materialize its state — the engine is NOT handed the base), then edit → commit.
  await ws.checkout();
  const checkoutVersion = await ws.baseVersion(); // should equal the shared version
  const checkoutProject = await ws.project(); // should be the server's state (title "orig")
  await ws.edit([titleOp("edited")]);
  const commit = await ws.commit("offline edit");
  const head = await get(cfg.serverUrl + `/projects/${cfg.projectId}/head?branch=${cfg.branch}`, sessionId);
  const update = await ws.update("PreferLocal"); // at head now → UP_TO_DATE

  // 4. Crash recovery: an uncommitted edit must survive a worker restart, and `checkout` on the restarted worker must
  //    RECOVER the local workspace (its snapshot + pending log) rather than re-fetch — never clobbering the edit.
  await ws.edit([titleOp("uncommitted")]);
  const pendingBefore = await ws.pending();
  worker.terminate();

  const worker2 = new Worker(cfg.workerUrl);
  const ws2 = workspaceFacade(await connectMergeCoreWorker(worker2, workerCfg));
  await ws2.checkout(); // already checked out locally → recovers from the persisted snapshot + pending log
  const pendingAfter = await ws2.pending();
  const baseAfter = await ws2.baseVersion();
  const projectAfter = await ws2.project();
  worker2.terminate();

  // 5. Belt-and-braces: force the NDJSON streaming-commit path against the LIVE server. `commitStream` POSTs
  //    `/commit-stream` with a header line then one operation per line (Content-Type application/x-ndjson) — the exact
  //    body the desktop client streams — so this proves the real server accepts the browser's raw NDJSON commit, which
  //    a fake-fetch unit test cannot. It commits onto the head the worker's buffered commit produced (title "edited").
  const streamedOp = {
    op: "attribute",
    element: "book",
    feature: "title",
    oldValue: { k: "s", v: "edited" },
    newValue: { k: "s", v: "streamed" },
  };
  const streamCommit = await endpoint.commitStream(
    cfg.projectId,
    cfg.branch,
    head.version,
    [streamedOp],
    { author: "e2e", timestamp: null, message: "streamed commit" },
    { forceStream: true },
  );
  const headAfterStream = await get(cfg.serverUrl + `/projects/${cfg.projectId}/head?branch=${cfg.branch}`, sessionId);

  // 6. Idempotency (spec §14.3): a commit retried with the SAME `X-Idempotency-Key` returns the already-committed
  //    version instead of appending a duplicate — proving the token plumbing end-to-end against the LIVE server. The
  //    retry carries the same (now-stale) base on purpose: the server checks the token BEFORE the base, so the duplicate
  //    is de-duplicated rather than rejected as stale.
  const idemKey = "e2e-idem-" + headAfterStream.version;
  const idemBase = headAfterStream.version;
  const idemLog = { author: "e2e", timestamp: null, message: "idempotent commit" };
  const idemPackage = {
    operations: [{ op: "attribute", element: "book", feature: "title", oldValue: { k: "s", v: "streamed" }, newValue: { k: "s", v: "idempotent" } }],
    logMessage: idemLog,
  };
  const idem1 = await endpoint.commit(cfg.projectId, cfg.branch, idemBase, idemPackage, idemLog, { idempotencyKey: idemKey });
  const headAfterIdem1 = await get(cfg.serverUrl + `/projects/${cfg.projectId}/head?branch=${cfg.branch}`, sessionId);
  const idem2 = await endpoint.commit(cfg.projectId, cfg.branch, idemBase, idemPackage, idemLog, { idempotencyKey: idemKey });
  const headAfterIdem2 = await get(cfg.serverUrl + `/projects/${cfg.projectId}/head?branch=${cfg.branch}`, sessionId);

  // 7. Commit-first optimistic push over the LIVE server (spec §7.1, `WorkspaceFacade.commitWithRebase`). The worker's
  //    durable local workspace still sits at the buffered `commit.version` with the "uncommitted" edit pending — but the
  //    steps above advanced the server head out of band (stream + idempotent commits) to `headAfterIdem2`, so that base
  //    is now genuinely STALE. A fresh worker recovers that local state and calls `commitWithRebase`: its first commit
  //    hits a real HTTP 409 → `ConflictError`, the loop reconciles the server's span (PreferLocal: the concurrent
  //    same-attribute edit is re-recorded against the new base), and retries the commit — landing `phase: "commit"`
  //    COMMITTED on top of the live head. This exercises the production commit-first recovery path end to end against the
  //    real server's optimistic-concurrency + real merge engine (the counterpart to the deterministic the engine-soak tier proof).
  const worker3 = new Worker(cfg.workerUrl);
  const ws3 = workspaceFacade(await connectMergeCoreWorker(worker3, workerCfg));
  await ws3.checkout(); // recovers the local workspace (stale base + the pending "uncommitted" edit)
  const rebaseBaseBefore = await ws3.baseVersion(); // == commit.version — behind the live head
  const rebase = await ws3.commitWithRebase("commit-first recover"); // 409 → update(PreferLocal) → retry → COMMITTED
  const rebaseBaseAfter = await ws3.baseVersion();
  const rebasePending = await ws3.pending(); // committed → empty
  const headAfterRebase = await get(cfg.serverUrl + `/projects/${cfg.projectId}/head?branch=${cfg.branch}`, sessionId);

  // 8. A delete written without first removing the references to the element — what an app's first version of
  //    "delete" looks like — committed from an UP-TO-DATE workspace, so no merge is there to repair it. Two notes are
  //    created and cited from the book. One is then deleted by a raw package sent past the client, which shows what
  //    this server does with such a delete on its own; the other is deleted through the client.
  const note = (id: string) => ({ id, type: "Note", attributes: {}, references: {}, maps: {}, featureMaps: {}, multiAttributes: {} });
  const create = (id: string) => ({ op: "createDelete", isDelete: false, elements: [note(id)] });
  const remove = (id: string) => ({ op: "createDelete", isDelete: true, elements: [note(id)] });
  const cite = (target: string) => ({
    op: "multiRef", element: "book", feature: "notes", bidirectional: false, opposite: null,
    isAdd: true, index: 0, values: [target], unique: true,
  });
  const notesOf = (project: unknown) => {
    const elements = (project as { elements: Array<{ id: string; references?: Record<string, string[]> }> }).elements;
    return { ids: elements.map((e) => e.id), cited: elements.find((e) => e.id === "book")?.references?.notes ?? [] };
  };
  await ws3.edit([create("note-raw"), create("note-client"), cite("note-raw"), cite("note-client")]);
  const notesCommit = await ws3.commit("two notes, both cited");
  const rawLog = { author: "e2e", timestamp: null, message: "a careless delete, sent past the client" };
  const rawDelete = await endpoint.commit(
    cfg.projectId, cfg.branch, notesCommit.version, { operations: [remove("note-raw")], logMessage: rawLog }, rawLog,
  );
  const afterRawDelete = notesOf((await endpoint.checkout(cfg.projectId, cfg.branch)).project);
  await ws3.update("PreferLocal"); // nothing pending: a fast-forward, so the workspace is up to date and no merge runs
  await ws3.edit([remove("note-client")]);
  const clientDelete = await ws3.commit("the same careless delete, through the client");
  const afterClientDelete = notesOf((await endpoint.checkout(cfg.projectId, cfg.branch)).project);
  const workspaceAfterClientDelete = notesOf(await ws3.project());
  const pendingAfterClientDelete = await ws3.pending();
  worker3.terminate();

  return {
    baseVersion, checkoutVersion, checkoutProject, commit, head, update,
    pendingBefore, pendingAfter, baseAfter, projectAfter, streamCommit, headAfterStream,
    idem1, idem2, headAfterIdem1, headAfterIdem2,
    rebaseBaseBefore, rebase, rebaseBaseAfter, rebasePending, headAfterRebase, headAfterIdem2Version: headAfterIdem2.version,
    rawDelete, afterRawDelete, clientDelete, afterClientDelete, workspaceAfterClientDelete, pendingAfterClientDelete,
  };
};
