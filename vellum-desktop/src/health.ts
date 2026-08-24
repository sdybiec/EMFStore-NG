import { ServerNotReadyError } from "./errors.js";

/** The ambient capabilities the probe needs, injected so it is unit-testable without a real clock or network. */
export interface ReadyProbeDeps {
  readonly fetch: typeof fetch;
  readonly sleep: (ms: number) => Promise<void>;
}

export interface ReadyProbeOptions {
  /** How many times to poll before giving up. Default 50. */
  readonly attempts?: number;
  /** Delay between polls, ms. Default 200 (≈10s total at the default attempt count). */
  readonly delayMs?: number;
  /**
   * The path to probe. Default `/` — an unauthenticated request whose *any* HTTP response proves the port is up.
   * The phase-0 CORS `OPTIONS` preflight is also unauthenticated; `/` with GET is simplest and provider-agnostic.
   */
  readonly path?: string;
}

/**
 * Poll `baseUrl` until the server answers HTTP, or the attempt budget is exhausted.
 *
 * Readiness here means "the port answers HTTP", not "the request succeeded": a 401/404/405 still proves the server
 * bound its socket and is routing, which is all the sidecar needs before it hands the base URL to the client (the
 * client then does the real authenticated login). A thrown fetch — connection refused while the JVM is still
 * booting — counts as "not up yet" and is retried.
 */
export async function httpReadyProbe(
  baseUrl: string,
  deps: ReadyProbeDeps,
  options: ReadyProbeOptions = {},
): Promise<void> {
  const attempts = options.attempts ?? 50;
  const delayMs = options.delayMs ?? 200;
  const path = options.path ?? "/";
  const url = baseUrl.replace(/\/$/, "") + path;

  let lastError: unknown;
  for (let attempt = 0; attempt < attempts; attempt++) {
    try {
      await deps.fetch(url, { method: "GET" });
      return; // any response — the server is up and routing
    } catch (error) {
      lastError = error;
    }
    if (attempt < attempts - 1) {
      await deps.sleep(delayMs);
    }
  }
  throw new ServerNotReadyError(
    `server at ${baseUrl} did not answer after ${attempts} attempt(s)`,
    lastError,
  );
}
