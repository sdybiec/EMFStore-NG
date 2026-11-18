import { connectMergeCoreWorker, workspaceFacade, VellumTransport, RepositoryEndpoint } from "../dist/index.js";
import type { WorkspaceFacade } from "../dist/index.js";
// Import the framework bindings from their *source* so esbuild resolves `svelte/store` / `vue` / `react` from each
// adapter's own node_modules (no framework dep needed here), and we exercise the real published binding logic, not a copy.
import { workspaceStore } from "../../vellum-svelte-web/src/workspace.js";
import { useWorkspace as useVueWorkspace } from "../../vellum-vue-web/src/useWorkspace.js";
import { useWorkspace as useReactWorkspace } from "../../vellum-react-web/src/useWorkspace.js";
// React and its DOM renderer by path into the React adapter's node_modules: the hook above imports `react`, which
// resolves to this same file, so the renderer, the component and the hook share one React instance.
import { createElement } from "../../vellum-react-web/node_modules/react/index.js";
import { createRoot } from "../../vellum-react-web/node_modules/react-dom/client.js";

/**
 * The browser side of the framework-adapter real-browser + live-server exercise (ADR 0015 phase 4). It drives each
 * offline-editing binding — **Svelte** `workspaceStore`, **Vue** `useWorkspace`, **React** `useWorkspace` — against the
 * *real* J2CL `WorkspaceHost` in a Web Worker (over real OPFS + IndexedDB + `fetch`) and a live Vellum server, and reads
 * the binding's own reactive state exactly as a component would: Svelte via `subscribe`, Vue via the returned refs'
 * `.value`, React from a rendered component's latest render.
 *
 * <p>One scenario, run identically for all three:
 *
 * <ol>
 *   <li>checkout → edit → commit, asserting the binding tracked each step and the live head advanced;</li>
 *   <li>edit → {@code revert}, asserting the binding shows the committed state again with nothing pending;</li>
 *   <li>{@code forget} (on the facade, which the bindings deliberately do not wrap), read straight away: the binding
 *       is not told, so it still shows the deleted workspace, and a {@code refresh} rejects without changing that;</li>
 *   <li>{@code checkoutVersion} back to the shared version, asserting the binding shows that past state;</li>
 *   <li>{@code checkoutVersion} again over the workspace that now exists, which the host refuses, asserting the
 *       binding surfaces the refusal and still shows the past state.</li>
 * </ol>
 *
 * The last three were added when the bindings began wrapping {@code revert} and {@code checkoutVersion}. Until then
 * no real-browser tier called either verb, and none had ever called the facade's {@code checkoutVersion} at all.
 * React was added here at the same time: its binding had real-browser coverage only through the example SPA, which
 * never reverts or checks out a past version.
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
/** An edit of the book's title from `from` to `to`; `from` must be the current value, so its reverse is exact. */
const titleOp = (from: string, to: string) => ({
  op: "attribute",
  element: "book",
  feature: "title",
  oldValue: { k: "s", v: from },
  newValue: { k: "s", v: to },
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
  return { version: co.version, title: titleIn(co.project) };
}

function titleIn(project: unknown): string | undefined {
  return ((project as any)?.elements ?? []).find((e: any) => e.id === "book")?.attributes?.title?.v;
}

/** What the scenario needs from a binding: its current reactive state, and its verbs. */
interface Bound {
  read(): { baseVersion: string | null; pending: unknown[]; hasPending: boolean; project: unknown; error: unknown };
  refresh(): Promise<void>;
  edit(ops: unknown[]): Promise<void>;
  commitWithRebase(message: string): Promise<any>;
  revert(): Promise<void>;
  checkoutVersion(version: string): Promise<{ version: string }>;
  /** Resolves once the framework has applied the binding's latest state (a no-op where reads are synchronous). */
  settle(): Promise<void>;
  dispose(): void;
}

/** The view of the binding's state each step records. */
function snapshot(b: Bound) {
  const s = b.read();
  return {
    baseVersion: s.baseVersion,
    pending: s.pending.length,
    hasPending: s.hasPending,
    title: titleIn(s.project),
    error: s.error ? String((s.error as Error).message ?? s.error) : null,
  };
}

async function scenario(cfg: AdapterConfig, bind: (facade: WorkspaceFacade) => Bound) {
  const { endpoint, facade, worker, sharedVersion } = await openFacade(cfg);
  const b = bind(facade);
  try {
    await b.refresh(); // populate from the checked-out base
    await b.settle();
    const afterCheckout = snapshot(b);

    await b.edit([titleOp("orig", cfg.value)]);
    await b.settle();
    const afterEdit = snapshot(b);

    const commit = await b.commitWithRebase(`${cfg.projectId} commit`);
    await b.settle();
    const afterCommit = snapshot(b);
    const head = await headOf(endpoint, cfg.projectId, cfg.branch);

    // revert: an edit on top of the commit, discarded through the binding.
    await b.edit([titleOp(cfg.value, cfg.value + "-discarded")]);
    await b.settle();
    const beforeRevert = snapshot(b);
    await b.revert();
    await b.settle();
    const afterRevert = snapshot(b);

    // checkoutVersion: the host refuses it over an existing workspace, so forget first. `forget` is on the facade,
    // not the binding: the bindings leave it unwrapped because a refresh after it would read a workspace that is gone.
    await facade.forget();
    // Read the binding straight away. It is not told about a forget, so it still holds its last read; and a refresh
    // cannot replace that, because every engine read now fails ("workspace not opened"). Recorded as it is, so the
    // check states the contract an app relies on: after forget, hand the binding a new facade or null.
    await b.settle();
    const afterForget = snapshot(b);
    let forgetRefresh: string | null = null;
    try {
      await b.refresh();
    } catch (e) {
      forgetRefresh = String((e as Error).message ?? e);
    }
    await b.settle();
    const afterForgetRefresh = snapshot(b);

    const checkedOut = await b.checkoutVersion(sharedVersion);
    await b.settle();
    const afterCheckoutVersion = snapshot(b);

    // And again, now that the workspace exists: refused, and the binding must say so without losing its display.
    let refusal: string | null = null;
    try {
      await b.checkoutVersion(sharedVersion);
    } catch (e) {
      refusal = String((e as Error).message ?? e);
    }
    await b.settle();
    const afterRefusal = snapshot(b);

    return {
      sharedVersion, afterCheckout, afterEdit, commit, afterCommit, head,
      beforeRevert, afterRevert, afterForget, forgetRefresh, afterForgetRefresh,
      checkedOut, afterCheckoutVersion, refusal, afterRefusal,
    };
  } finally {
    b.dispose();
    worker.terminate();
  }
}

type Runner = (cfg: AdapterConfig) => Promise<unknown>;
const w = window as unknown as { runSvelte: Runner; runVue: Runner; runReact: Runner };

// Svelte: the store's emitted WorkspaceState, read through subscribe. Svelte updates synchronously.
w.runSvelte = (cfg) =>
  scenario(cfg, (facade) => {
    const store = workspaceStore(facade);
    let state: any;
    const unsub = store.subscribe((s) => (state = s));
    return {
      read: () => state,
      refresh: store.refresh,
      edit: store.edit,
      commitWithRebase: (m) => store.commitWithRebase(m),
      revert: store.revert,
      checkoutVersion: store.checkoutVersion,
      settle: async () => {},
      dispose: unsub,
    };
  });

// Vue: the composable's returned refs, read through .value, as a template would. Refs update synchronously.
w.runVue = (cfg) =>
  scenario(cfg, (facade) => {
    const ws = useVueWorkspace(facade);
    return {
      read: () => ({
        baseVersion: ws.baseVersion.value,
        pending: ws.pending.value,
        hasPending: ws.hasPending.value,
        project: ws.project.value,
        error: ws.error.value,
      }),
      refresh: ws.refresh,
      edit: ws.edit,
      commitWithRebase: (m) => ws.commitWithRebase(m),
      revert: ws.revert,
      checkoutVersion: ws.checkoutVersion,
      settle: async () => {},
      dispose: () => {},
    };
  });

// React: a rendered component holding the hook; each render publishes the hook's result. React applies state on its
// own schedule, so after each verb the scenario waits until the binding is idle and rendering has stopped.
w.runReact = (cfg) =>
  scenario(cfg, (facade) => {
    let latest: any = null;
    let renders = 0;
    function Probe() {
      latest = useReactWorkspace(facade);
      renders++;
      return null;
    }
    const host = document.createElement("div");
    document.body.appendChild(host);
    const root = createRoot(host);
    root.render(createElement(Probe));
    const whenRendered = async () => {
      for (let i = 0; i < 200 && latest === null; i++) await new Promise((r) => setTimeout(r, 10));
      if (latest === null) throw new Error("React never rendered the probe");
    };
    const call = <T>(verb: (h: any) => Promise<T>) => async (): Promise<T> => {
      await whenRendered();
      return verb(latest);
    };
    return {
      read: () => latest,
      refresh: call((h) => h.refresh()),
      edit: (ops) => call((h) => h.edit(ops))(),
      commitWithRebase: (m) => call((h) => h.commitWithRebase(m))(),
      revert: call((h) => h.revert()),
      checkoutVersion: (v) => call((h) => h.checkoutVersion(v))(),
      settle: async () => {
        let last = -1;
        for (let i = 0; i < 300; i++) {
          await new Promise((r) => setTimeout(r, 10));
          if (renders === last && latest && !latest.busy) return;
          last = renders;
        }
        throw new Error("React did not settle within 3 s");
      },
      dispose: () => {
        root.unmount();
        host.remove();
      },
    };
  });
