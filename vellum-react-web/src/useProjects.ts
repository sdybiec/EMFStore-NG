import { useCallback, useEffect, useRef, useState } from "react";
import { useVellumClient } from "./context.js";

export interface UseProjectsResult {
  /** The project ids the logged-in caller can read. */
  projects: string[];
  loading: boolean;
  /** The error from the last failed load, or null. */
  error: unknown;
  /** Re-fetches the project list. */
  reload: () => void;
}

/**
 * Loads the server's project catalog (`RepositoryGateway.listProjects`) on mount and exposes it reactively (ADR 0015
 * phase 4). {@link UseProjectsResult.reload} re-fetches — e.g. after a login or a version event. A load that resolves
 * after the component unmounts is ignored.
 */
export function useProjects(): UseProjectsResult {
  const client = useVellumClient();
  const [projects, setProjects] = useState<string[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const mounted = useRef(true);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  const reload = useCallback(() => {
    setLoading(true);
    setError(null);
    client.projects.listProjects().then(
      (list) => {
        if (mounted.current) {
          setProjects(list);
          setLoading(false);
        }
      },
      (err) => {
        if (mounted.current) {
          setError(err);
          setLoading(false);
        }
      },
    );
  }, [client]);

  useEffect(() => {
    reload();
  }, [reload]);

  return { projects, loading, error, reload };
}
