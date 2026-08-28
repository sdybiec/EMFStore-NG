import type { FetchLike } from "../transport.js";
import type { WorkspaceRpc } from "../runtime/facade.js";

/**
 * One row of the Sync Trace — the browser counterpart of the desktop kit's `TraceEntry`
 * (`repository-clientkit`'s `diag` package), with the same field set so a trace exported from a browser and one
 * exported from the workbench read the same and can be diffed against each other.
 *
 * `correlationId` is the `X-Correlation-Id` the transport actually put on the wire, so a row here joins to the
 * server's log for the same request. It is null for rows that never touched HTTP — a worker RPC, a connectivity
 * transition — which is itself the useful distinction when a commit "did nothing".
 */
export interface TraceEntry {
  /** Monotonic sequence within the recorder. */
  seq: number;
  /** Wall-clock start (epoch millis). */
  startMillis: number;
  /** Elapsed time in millis. */
  durationMillis: number;
  /** What ran: an HTTP method + path, a workspace verb (`commit`, `update`), or an app-supplied label. */
  op: string;
  /** The project involved, or null. */
  projectId: string | null;
  /** The `X-Correlation-Id` sent with the request, or null when the operation made no HTTP call. */
  correlationId: string | null;
  /** Summarized outcome — an HTTP status, a verb's status field, `OK`, or `ERROR`. */
  status: string;
  /** True when the operation threw or rejected. */
  error: boolean;
  /** Extra detail (an error message, a byte count), or null. */
  detail: string | null;
}

/** Where a recorded operation came from — enough to filter a noisy trace down to one layer. */
export type TraceSource = "http" | "worker" | "app";

export interface DiagnosticsRecorderOptions {
  /** Ring-buffer size; the oldest row is dropped past it. Default 200, matching the desktop recorder. */
  capacity?: number;
  /** Injectable clock (epoch millis) for deterministic tests. Defaults to `Date.now`. */
  now?: () => number;
}

/**
 * The Sync Trace recorder: a bounded ring buffer of timed operations, fed by thin decorators over seams the client
 * already has rather than by any change to the client itself. Nothing records unless an app opts in, so the normal
 * path pays nothing — the same principle as the desktop kit's recorder, which exists only in the Developer
 * perspective.
 *
 * Feed it by wrapping what an app already constructs:
 *
 * ```ts
 * const recorder = new DiagnosticsRecorder();
 * const client = VellumClient.open(baseUrl, { fetch: recordingFetch(fetch, recorder) });
 * const ws = workspaceFacade(recordingRpc(rpc, recorder, projectId));
 * ```
 *
 * …and read it with {@link entries}, {@link subscribe} for live updates, or {@link toNdjson} for a bug report.
 */
export class DiagnosticsRecorder {
  private readonly capacity: number;
  private readonly now: () => number;
  private readonly buffer: TraceEntry[] = [];
  private readonly listeners = new Set<() => void>();
  private seq = 0;

  constructor(options: DiagnosticsRecorderOptions = {}) {
    this.capacity = options.capacity ?? 200;
    if (this.capacity < 1) {
      throw new Error(`capacity must be >= 1: ${this.capacity}`);
    }
    this.now = options.now ?? (() => Date.now());
  }

  /** The recorded rows, oldest first. A copy — mutating it does not affect the recorder. */
  entries(): TraceEntry[] {
    return this.buffer.slice();
  }

  /** How many rows are held (never more than the capacity). */
  size(): number {
    return this.buffer.length;
  }

  /** Drops every row. The sequence counter keeps going, so ids stay unique across a clear. */
  clear(): void {
    this.buffer.length = 0;
    this.notify();
  }

  /** Subscribe to "a row was added or the buffer was cleared"; returns an unsubscribe. */
  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  /** Appends a fully-formed row. Prefer {@link around} — this exists for events that are not a call, e.g. going offline. */
  record(entry: Omit<TraceEntry, "seq">): TraceEntry {
    const row: TraceEntry = { seq: ++this.seq, ...entry };
    this.buffer.push(row);
    if (this.buffer.length > this.capacity) {
      this.buffer.shift(); // ring: oldest out
    }
    this.notify();
    return row;
  }

  /**
   * Runs `action`, timing it and recording the outcome. On success the row's status is `summarize(result)`; on a
   * rejection the row is `ERROR` with the message as detail **and the error is rethrown** — recording must never
   * change what the app sees.
   */
  async around<T>(
    op: string,
    projectId: string | null,
    action: () => Promise<T>,
    summarize: (result: T) => string = () => "OK",
    detail: (result: T) => string | null = () => null,
  ): Promise<T> {
    const startMillis = this.now();
    try {
      const result = await action();
      this.record({
        startMillis,
        durationMillis: this.now() - startMillis,
        op,
        projectId,
        correlationId: null,
        status: summarize(result),
        error: false,
        detail: detail(result),
      });
      return result;
    } catch (err) {
      this.record({
        startMillis,
        durationMillis: this.now() - startMillis,
        op,
        projectId,
        correlationId: null,
        status: "ERROR",
        error: true,
        detail: err instanceof Error ? err.message : String(err),
      });
      throw err;
    }
  }

  /** The trace as NDJSON — one JSON object per line, for pasting into a bug report. */
  toNdjson(): string {
    return this.buffer.map((e) => JSON.stringify(e)).join("\n");
  }

  /**
   * A compact summary for a panel header: totals, error count, and the slowest row. Derived here rather than in
   * each framework's view so the three adapters render the same numbers.
   */
  summary(): { count: number; errors: number; totalMillis: number; slowest: TraceEntry | null } {
    let errors = 0;
    let totalMillis = 0;
    let slowest: TraceEntry | null = null;
    for (const e of this.buffer) {
      if (e.error) errors += 1;
      totalMillis += e.durationMillis;
      if (!slowest || e.durationMillis > slowest.durationMillis) slowest = e;
    }
    return { count: this.buffer.length, errors, totalMillis, slowest };
  }

  private notify(): void {
    for (const listener of this.listeners) listener();
  }
}

/** `METHOD /path` — the query string is dropped, so repeated calls to one endpoint group in the trace. */
function httpOp(method: string, url: string): string {
  let path = url;
  try {
    path = new URL(url).pathname;
  } catch {
    path = url.split("?")[0] ?? url;
  }
  return `${method} ${path}`;
}

/**
 * Wraps a `fetch` so every HTTP call the client makes becomes a trace row, carrying the `X-Correlation-Id` the
 * transport put on the request — the id that joins this row to the server's log for the same call.
 *
 * A non-2xx response is recorded with its status and marked as an error, because that is what a developer is
 * looking for; it is still returned normally, since interpreting the status is the transport's job, not the
 * recorder's. A transport-level rejection (offline, DNS, abort) is recorded and rethrown.
 */
export function recordingFetch(fetch: FetchLike, recorder: DiagnosticsRecorder, projectId: string | null = null): FetchLike {
  return async (input, init) => {
    const method = init?.method ?? "GET";
    const headers = (init?.headers ?? {}) as Record<string, string>;
    const correlationId = headers["X-Correlation-Id"] ?? null;
    const startMillis = Date.now();
    try {
      const response = await fetch(input, init);
      recorder.record({
        startMillis,
        durationMillis: Date.now() - startMillis,
        op: httpOp(method, input),
        projectId,
        correlationId,
        status: String(response.status),
        error: !response.ok,
        detail: response.ok ? null : response.statusText || null,
      });
      return response;
    } catch (err) {
      recorder.record({
        startMillis,
        durationMillis: Date.now() - startMillis,
        op: httpOp(method, input),
        projectId,
        correlationId,
        status: "ERROR",
        error: true,
        detail: err instanceof Error ? err.message : String(err),
      });
      throw err;
    }
  };
}

/** Reads a status out of whatever a workspace verb resolved to, so a row says `COMMITTED` rather than `OK`. */
function rpcStatus(result: unknown): string {
  if (result && typeof result === "object") {
    const r = result as { status?: unknown; phase?: unknown };
    if (typeof r.status === "string") return r.status;
    if (typeof r.phase === "string") return r.phase;
  }
  return "OK";
}

/**
 * Wraps a {@link WorkspaceRpc} so every worker call — `record`, `update`, `commit`, the reads — becomes a trace
 * row. These are the operations with no HTTP of their own, so without this a trace shows the network and hides
 * the engine, which is exactly backwards when diagnosing an offline session.
 */
export function recordingRpc(rpc: WorkspaceRpc, recorder: DiagnosticsRecorder, projectId: string | null = null): WorkspaceRpc {
  return {
    call<T>(method: string, ...args: unknown[]): Promise<T> {
      return recorder.around<T>(`ws.${method}`, projectId, () => rpc.call<T>(method, ...args), rpcStatus);
    },
  };
}
