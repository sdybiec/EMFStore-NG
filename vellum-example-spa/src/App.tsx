import { useCallback, useEffect, useState } from "react";
import type { VellumClient, WorkspaceRegistry as WorkspaceRegistryType, WorkspaceEntry } from "@vellum/client";
import {
  WorkspaceRegistry,
  IndexedDbWorkspaceStore,
  MemoryWorkspaceStore,
  indexedDbSupported,
  clearReadCache,
} from "@vellum/client";
import { VellumProvider } from "@vellum/react";
import { LoginForm } from "./components/LoginForm";
import { ProjectList } from "./components/ProjectList";
import { LocalCatalog } from "./components/LocalCatalog";
import { ProjectDetail } from "./components/ProjectDetail";

/**
 * The example SPA (ADR 0015 phase 4): a Rubric-model browser workspace on `@vellum/client` + `@vellum/react`. It
 * demonstrates the online + realtime surface end to end — connect, browse the server catalog and the local "opened"
 * catalog (`WorkspaceSdk.list` via `WorkspaceRegistry`), and open a Rubric project to see its schema/metadata, its
 * structure (`WorkspaceSdk.dir` via `WorkspaceDirectory`), version history, live collaborators, and auto-update on a
 * remote commit. Live schema-driven editing is provided by the offline engine (J2CL, a Web Worker).
 */
export function App() {
  const [client, setClient] = useState<VellumClient | null>(null);
  const [username, setUsername] = useState<string | null>(null);
  const [selected, setSelected] = useState<string | null>(null);
  const [registry, setRegistry] = useState<WorkspaceRegistryType | null>(null);
  const [recent, setRecent] = useState<WorkspaceEntry[]>([]);

  // The local workspace catalog persists across reloads (IndexedDB), falling back to memory where it is unavailable.
  useEffect(() => {
    let cancelled = false;
    void (async () => {
      const store = indexedDbSupported()
        ? await IndexedDbWorkspaceStore.open("vellum-example-spa")
        : new MemoryWorkspaceStore();
      if (!cancelled) setRegistry(new WorkspaceRegistry(store));
    })();
    return () => {
      cancelled = true;
    };
  }, []);

  const reloadRecent = useCallback(() => {
    void registry?.list().then(setRecent);
  }, [registry]);
  useEffect(() => reloadRecent(), [reloadRecent]);

  const forget = useCallback(
    async (projectId: string) => {
      await registry?.remove(projectId);
      if (selected === projectId) setSelected(null);
      reloadRecent();
    },
    [registry, selected, reloadRecent],
  );

  if (!client) {
    return <LoginForm onConnected={(c, user) => { setClient(c); setUsername(user); }} />;
  }

  async function disconnect() {
    setSelected(null);
    setClient(null);
    setUsername(null);
    await client?.logout();
    // Drop the offline read cache so a signed-out browser can't serve the previous session's reads.
    await clearReadCache().catch(() => undefined);
  }

  return (
    <VellumProvider client={client}>
      <header className="topbar">
        <h1>Vellum · Rubric SPA</h1>
        <button type="button" onClick={disconnect}>
          Disconnect
        </button>
      </header>
      <main className="layout">
        <div className="sidebar">
          <ProjectList selected={selected} onSelect={setSelected} />
          <LocalCatalog entries={recent} selected={selected} onSelect={setSelected} onForget={forget} />
        </div>
        {selected ? (
          <ProjectDetail projectId={selected} registry={registry} onRegistered={reloadRecent} me={username} />
        ) : (
          <section className="panel empty">
            Select a project to see its Rubric schema, structure, history, and collaborators.
          </section>
        )}
      </main>
    </VellumProvider>
  );
}
