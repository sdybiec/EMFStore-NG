import { useState } from "react";
import type { VellumClient } from "@vellum/client";
import { VellumProvider } from "@vellum/react";
import { LoginForm } from "./components/LoginForm";
import { ProjectList } from "./components/ProjectList";
import { ProjectDetail } from "./components/ProjectDetail";

/**
 * The example SPA (ADR 0015 phase 4): a Rubric-model browser workspace on `@vellum/client` + `@vellum/react`. It
 * demonstrates the online + realtime surface end to end — connect, browse the project catalog, and open a Rubric
 * project to see its schema/metadata, version history, live collaborators ("also here"), and auto-update on a remote
 * commit. Live schema-driven editing is provided by the offline engine (J2CL, engine-gated); this app shows everything
 * the online client can do today.
 */
export function App() {
  const [client, setClient] = useState<VellumClient | null>(null);
  const [selected, setSelected] = useState<string | null>(null);

  if (!client) {
    return <LoginForm onConnected={setClient} />;
  }

  async function disconnect() {
    setSelected(null);
    setClient(null);
    await client?.logout();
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
        <ProjectList selected={selected} onSelect={setSelected} />
        {selected ? (
          <ProjectDetail projectId={selected} />
        ) : (
          <section className="panel empty">Select a project to see its Rubric schema, history, and collaborators.</section>
        )}
      </main>
    </VellumProvider>
  );
}
