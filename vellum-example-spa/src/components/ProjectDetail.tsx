import { useCallback, useEffect, useState } from "react";
import type { ProjectDetails, VersionSummary } from "@vellum/client";
import { useVellumClient, usePresence, useVersionEvents } from "@vellum/react";

/**
 * A Rubric project's detail view: its recorded metamodel (the Rubric schema id) and content-type, its version history,
 * and the live collaborators. It **auto-updates** — a remote commit's version event re-fetches — and shows the "also
 * here" presence. Editing the model is the offline engine's job (engine-gated); this view is read-only.
 */
export function ProjectDetail({ projectId }: { projectId: string }) {
  const client = useVellumClient();
  const [details, setDetails] = useState<ProjectDetails | null>(null);
  const [history, setHistory] = useState<VersionSummary[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);

  const load = useCallback(() => {
    setLoading(true);
    setError(null);
    Promise.all([client.projects.details(projectId), client.history.history(projectId)]).then(
      ([d, h]) => {
        setDetails(d);
        setHistory(h);
        setLoading(false);
      },
      (err) => {
        setError(err);
        setLoading(false);
      },
    );
  }, [client, projectId]);

  useEffect(() => load(), [load]);

  // Auto-update: a remote commit re-fetches the details + history.
  const { event, status } = useVersionEvents(projectId, () => load());
  // "Also here": who else is editing.
  const { peers } = usePresence(projectId);

  return (
    <section className="panel detail">
      <div className="panel-head">
        <h2>{projectId}</h2>
        <span className={`badge ${status}`} title={`realtime: ${status}`}>
          ● {status}
        </span>
      </div>

      {loading && !details ? <p className="muted">Loading…</p> : null}
      {error ? <p className="error">{error instanceof Error ? error.message : String(error)}</p> : null}

      {details ? (
        <dl className="rubric">
          <dt>Rubric schema (metamodel)</dt>
          <dd>{details.metamodel ?? <span className="muted">— none recorded —</span>}</dd>
          <dt>Content-type</dt>
          <dd>{details.contentType ?? <span className="muted">— legacy —</span>}</dd>
          <dt>Head</dt>
          <dd className="mono">{details.head}</dd>
          <dt>Branches</dt>
          <dd>{details.branches.join(", ")}</dd>
        </dl>
      ) : null}

      <div className="alsohere">
        <h3>Also here ({peers.length})</h3>
        {peers.length === 0 ? (
          <p className="muted">No other collaborators.</p>
        ) : (
          <ul>
            {peers.map((peer) => (
              <li key={`${peer.user}:${peer.node}`}>
                <strong>{peer.user}</strong> at <span className="mono">{peer.node}</span>
              </li>
            ))}
          </ul>
        )}
      </div>

      <div className="history">
        <h3>History{event ? <span className="muted"> · latest {event.version}</span> : null}</h3>
        <ol>
          {history.map((v) => (
            <li key={v.id}>
              <span className="mono">{v.id}</span> · {v.operations} op{v.operations === 1 ? "" : "s"}
              {v.author ? ` · ${v.author}` : ""}
              {v.message ? ` — ${v.message}` : ""}
            </li>
          ))}
        </ol>
      </div>

      <p className="muted note">
        Read-only: editing this Rubric model runs in the offline engine (a Web Worker; ADR 0015 phase 2).
      </p>
    </section>
  );
}
