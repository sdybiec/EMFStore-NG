import { connectMergeCoreWorker, workspaceFacade, VellumTransport, RepositoryEndpoint } from "../dist/index.js";
// Import the framework bindings from their *source* so esbuild resolves `svelte/store` / `vue` from each adapter's own
// node_modules (no svelte/vue dep needed here), and we exercise the real published binding logic, not a copy.
import { workspaceStore } from "../../vellum-svelte-web/src/workspace.js";
import { useWorkspace as useVueWorkspace } from "../../vellum-vue-web/src/useWorkspace.js";

/**
 * The browser side of the framework-adapter real-browser + live-server exercise (ADR 0015 phase 4). React's offline
 * binding is already proven in a real browser through the example SPA; this closes the same gap for the **Svelte**
 * (`workspaceStore`) and **Vue** (`useWorkspace`) offline-editing bindings — driving each against the *real* J2CL
 * `WorkspaceHost` in a Web Worker (over real OPFS + IndexedDB + `fetch`) against a live Vellum server, and asserting the
 * binding's own reactive state (`baseVersion` / `pending` / `hasPending`) tracks a real checkout → edit → commit and the
 * live server head advances with the edited value. Each binding is read exactly as a component would: Svelte via
 * `subscribe`, Vue via the returned refs' `.value` — no component/template compilation, just the reactive primitives.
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

interface AdapterConfig {
  serverUrl: string;
  username: string;
  password: string;
  projectId: string;
  branch: string;
  value: string;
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

/** Shared setup: login + share the project, then open the transpiled engine in a real Web Worker and check it out. */
async function openFacade(cfg: AdapterConfig) {
  const { sessionId } = await post(cfg.serverUrl + "/login", { username: cfg.username, password: cfg.password });
  const transport = new VellumTransport({ baseUrl: cfg.serverUrl });
  transport.setSession(sessionId);
  const endpoint = new RepositoryEndpoint(transport);
  const share = await endpoint.share(cfg.projectId, BASE, { author: "e2e", timestamp: null, message: "init" });

  const worker = new Worker(cfg.workerUrl);
  const facade = workspaceFacade(
    await connectMergeCoreWorker(worker, {
      bundleScripts: cfg.bundleScripts,
      projectId: cfg.projectId,
      baseUrl: cfg.serverUrl,
      sessionId,
      branch: cfg.branch,
    }),
  );
  await facade.checkout(); // materialize the shared base into the local workspace
  return { endpoint, facade, worker, sharedVersion: share.version };
}

async function headOf(endpoint: RepositoryEndpoint, projectId: string, branch: string) {
  const co = await endpoint.checkout(projectId, branch);
  const title = ((co.project as any)?.elements ?? []).find((e: any) => e.id === "book")?.attributes?.title?.v;
  return { version: co.version, title };
}

// Svelte: drive the workspaceStore through subscribe + verbs, reading the emitted WorkspaceState at each step.
(window as unknown as { runSvelte: (cfg: AdapterConfig) => Promise<unknown> }).runSvelte = async (cfg) => {
  const { endpoint, facade, worker, sharedVersion } = await openFacade(cfg);
  const store = workspaceStore(facade);
  let state: any;
  const unsub = store.subscribe((s) => (state = s));
  await store.refresh(); // populate from the checked-out base
  const afterCheckout = { baseVersion: state.baseVersion, hasPending: state.hasPending };

  await store.edit([titleOp(cfg.value)]);
  const afterEdit = { pending: state.pending.length, hasPending: state.hasPending, baseVersion: state.baseVersion };

  const commit = await store.commitWithRebase("svelte commit");
  const afterCommit = { pending: state.pending.length, baseVersion: state.baseVersion };

  const head = await headOf(endpoint, cfg.projectId, cfg.branch);
  unsub();
  worker.terminate();
  return { sharedVersion, afterCheckout, afterEdit, commit, afterCommit, head };
};

// Vue: drive the composable through its returned refs (.value), the same reads a template would make.
(window as unknown as { runVue: (cfg: AdapterConfig) => Promise<unknown> }).runVue = async (cfg) => {
  const { endpoint, facade, worker, sharedVersion } = await openFacade(cfg);
  const ws = useVueWorkspace(facade);
  await ws.refresh(); // populate from the checked-out base
  const afterCheckout = { baseVersion: ws.baseVersion.value, hasPending: ws.hasPending.value };

  await ws.edit([titleOp(cfg.value)]);
  const afterEdit = { pending: ws.pending.value.length, hasPending: ws.hasPending.value, baseVersion: ws.baseVersion.value };

  const commit = await ws.commitWithRebase("vue commit");
  const afterCommit = { pending: ws.pending.value.length, baseVersion: ws.baseVersion.value };

  const head = await headOf(endpoint, cfg.projectId, cfg.branch);
  worker.terminate();
  return { sharedVersion, afterCheckout, afterEdit, commit, afterCommit, head };
};
