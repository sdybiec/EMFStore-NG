import { VellumClient } from "../dist/index.js";
// Import the *online* bindings from each adapter's source so `svelte/store` / `vue` resolve from that adapter's own
// node_modules, and the published binding logic is what runs. These take a VellumClient (no framework context), so they
// drive headlessly — Svelte via subscribe, Vue via the returned refs.
import { projectsStore } from "../../vellum-svelte-web/src/projects.js";
import { versionEventsStore } from "../../vellum-svelte-web/src/versionEvents.js";
import { presenceStore } from "../../vellum-svelte-web/src/presence.js";
import { useProjects } from "../../vellum-vue-web/src/useProjects.js";
import { useVersionEvents } from "../../vellum-vue-web/src/useVersionEvents.js";
import { usePresence } from "../../vellum-vue-web/src/usePresence.js";

/**
 * The browser side of the framework-adapter **online**-binding real-browser + live-server exercise (ADR 0015 phase 3/4).
 * `run-adapters-live.mjs` covers the offline-editing binding; this covers the online, realtime ones — the project
 * catalog, the version-event SSE stream, and the presence WebSocket — for both **Svelte** (`projectsStore` /
 * `versionEventsStore` / `presenceStore`) and **Vue** (`useProjects` / `useVersionEvents` / `usePresence`). React's are
 * already proven live via the example SPA. Each binding runs against the real Vellum server same-origin (so the presence
 * WebSocket upgrade and the SSE stream work), read through the binding's own reactive surface: it lists the seeded
 * catalog, opens the SSE stream and sees a real commit arrive as a version event, and opens the presence channel.
 */

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
async function until(fn: () => boolean, label: string, ms = 20000): Promise<void> {
  const start = Date.now();
  while (Date.now() - start < ms) {
    if (fn()) return;
    await sleep(50);
  }
  throw new Error(`timeout waiting for: ${label}`);
}

interface OnlineConfig {
  serverUrl: string;
  username: string;
  password: string;
  branch: string;
  eventsProject: string;
  expectProjects: string[];
}

/** Commit one attribute edit to a fresh (title="orig") project, so a version event fires for subscribers. */
async function commitEdit(client: any, projectId: string, branch: string, value: string) {
  const co = await client.endpoint.checkout(projectId, branch);
  const op = { op: "attribute", element: "book", feature: "title", oldValue: { k: "s", v: "orig" }, newValue: { k: "s", v: value } };
  const log = { author: "e2e", timestamp: null, message: "online commit" };
  return client.endpoint.commit(projectId, branch, co.version, { operations: [op], logMessage: log }, log);
}

async function login(cfg: OnlineConfig) {
  const client = VellumClient.open(cfg.serverUrl);
  await client.login(cfg.username, cfg.password);
  return client as any;
}

// Svelte: drive the three online stores through subscribe, reading each emitted state.
(window as unknown as { runSvelteOnline: (cfg: OnlineConfig) => Promise<unknown> }).runSvelteOnline = async (cfg) => {
  const client = await login(cfg);

  const ps = projectsStore(client);
  let pstate: any;
  const unsubP = ps.subscribe((s) => (pstate = s));
  await until(() => !pstate.loading && pstate.projects.length > 0, "svelte projects loaded");
  const projects = pstate.projects.slice();
  unsubP();

  const ve = versionEventsStore(client, cfg.eventsProject);
  let vstate: any;
  const unsubV = ve.subscribe((s) => (vstate = s));
  await until(() => vstate.status === "open", "svelte SSE open");
  const commit = await commitEdit(client, cfg.eventsProject, cfg.branch, "svelte-online");
  await until(() => vstate.event && vstate.event.version === commit.version, "svelte version event");
  const eventVersion = vstate.event?.version;
  unsubV();

  const pr = presenceStore(client, cfg.eventsProject);
  let prstate: any;
  const unsubPr = pr.subscribe((s) => (prstate = s));
  await until(() => prstate.status === "open", "svelte presence open");
  const presenceStatus = prstate.status;
  unsubPr();

  return { projects, commitVersion: commit.version, eventVersion, presenceStatus };
};

// Vue: drive the three composables through their returned refs (.value).
(window as unknown as { runVueOnline: (cfg: OnlineConfig) => Promise<unknown> }).runVueOnline = async (cfg) => {
  const client = await login(cfg);

  const up = useProjects(client);
  await until(() => !up.loading.value && up.projects.value.length > 0, "vue projects loaded");
  const projects = up.projects.value.slice();

  const uve = useVersionEvents(client, cfg.eventsProject);
  await until(() => uve.status.value === "open", "vue SSE open");
  const commit = await commitEdit(client, cfg.eventsProject, cfg.branch, "vue-online");
  await until(() => uve.event.value != null && uve.event.value.version === commit.version, "vue version event");
  const eventVersion = uve.event.value?.version;

  const upr = usePresence(client, cfg.eventsProject);
  await until(() => upr.status.value === "open", "vue presence open");
  const presenceStatus = upr.status.value;

  return { projects, commitVersion: commit.version, eventVersion, presenceStatus };
};
