import {
  AuthError,
  ConflictError,
  ForbiddenError,
  LockUnavailableError,
  NetworkError,
  NotFoundError,
  PayloadTooLargeError,
  QuotaError,
  UnavailableError,
  ValidationError,
  VellumError,
} from "./errors.js";

/** The subset of `fetch` the transport needs — injectable so tests can supply a stub and the browser its native. */
export type FetchLike = (input: string, init?: RequestInit) => Promise<Response>;

export interface TransportOptions {
  /** Absolute base URL of the Vellum server, e.g. `https://vellum.example` (no trailing slash required). */
  baseUrl: string;
  /** Defaults to the global `fetch`. Supply one for tests or a custom (retrying) fetch. */
  fetch?: FetchLike;
  /** Mints an `X-Correlation-Id` per request so a browser action can be traced through the server logs. */
  correlationId?: () => string;
}

export interface RequestOptions {
  query?: Record<string, string | number | boolean | undefined>;
  /** A value to JSON-encode as the request body (sets `Content-Type: application/json`). */
  body?: unknown;
  /** `X-Idempotency-Key` — set on a retriable write (e.g. commit) so a replay is de-duplicated server-side. */
  idempotencyKey?: string;
  signal?: AbortSignal;
}

const SESSION_HEADER = "X-Session-Id";

/**
 * The HTTP transport for the Vellum JSON API: sets the session and correlation headers, encodes/decodes JSON, and maps
 * the server's status codes to the typed {@link VellumError} hierarchy. Holds the current session id (set by
 * {@link VellumClient.login}) and applies it to every request. Everything above this — the gateways — is transport
 * agnostic. Matches the wire contract of `RepositoryHttpClient` (the Java client) exactly.
 */
export class VellumTransport {
  private readonly baseUrl: string;
  private readonly fetchImpl: FetchLike;
  private readonly correlationId: () => string;
  private session: string | null = null;

  constructor(options: TransportOptions) {
    this.baseUrl = options.baseUrl.replace(/\/+$/, "");
    // The global `fetch` must be invoked with `this` === the global scope. A `WorkerGlobalScope` enforces this and
    // throws "Illegal invocation" if `fetch` is called as a bare method reference (a `window` is lenient), so bind the
    // default to `globalThis`. An injected `options.fetch` is used as-is (the caller owns its binding).
    const globalFetch = (globalThis as { fetch?: FetchLike }).fetch;
    const chosen = options.fetch ?? (globalFetch ? globalFetch.bind(globalThis) : undefined);
    if (!chosen) {
      throw new Error("no fetch available — pass options.fetch");
    }
    this.fetchImpl = chosen;
    this.correlationId = options.correlationId ?? defaultCorrelationId;
  }

  setSession(id: string | null): void {
    this.session = id;
  }

  currentSession(): string | null {
    return this.session;
  }

  /** The server base URL this transport targets (no trailing slash). */
  target(): string {
    return this.baseUrl;
  }

  /** Builds an absolute URL for `path` with an optional query string (undefined values are dropped). */
  url(path: string, query?: RequestOptions["query"]): string {
    const search = query
      ? Object.entries(query)
          .filter(([, v]) => v !== undefined)
          .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
          .join("&")
      : "";
    return this.baseUrl + path + (search ? `?${search}` : "");
  }

  async request<T>(method: string, path: string, options: RequestOptions = {}): Promise<T> {
    const headers: Record<string, string> = { "X-Correlation-Id": this.correlationId() };
    if (this.session) {
      headers[SESSION_HEADER] = this.session;
    }
    if (options.idempotencyKey) {
      headers["X-Idempotency-Key"] = options.idempotencyKey;
    }
    const init: RequestInit = { method, headers };
    if (options.body !== undefined) {
      headers["Content-Type"] = "application/json";
      init.body = JSON.stringify(options.body);
    }
    if (options.signal) {
      init.signal = options.signal;
    }

    let response: Response;
    try {
      response = await this.fetchImpl(this.url(path, options.query), init);
    } catch (cause) {
      throw new NetworkError(`request to ${path} failed (offline, TLS, or CORS)`, cause);
    }

    const text = await response.text();
    const parsed = text ? safeJson(text) : undefined;
    if (!response.ok) {
      throw toError(response, parsed);
    }
    return parsed as T;
  }

  /**
   * Sends a request with a **pre-encoded raw body** and an explicit `Content-Type` — the escape hatch the JSON
   * {@link request} isn't (it JSON-encodes its body). Used for the NDJSON streaming-commit path, whose body is one
   * header line plus one operation per line, not a single JSON document. Session/correlation/idempotency headers and
   * the typed-error mapping are applied identically to {@link request}; only the body encoding differs.
   */
  async requestRaw<T>(
    method: string,
    path: string,
    raw: { body: string; contentType: string; query?: RequestOptions["query"]; idempotencyKey?: string; signal?: AbortSignal },
  ): Promise<T> {
    const headers: Record<string, string> = {
      "X-Correlation-Id": this.correlationId(),
      "Content-Type": raw.contentType,
    };
    if (this.session) {
      headers[SESSION_HEADER] = this.session;
    }
    if (raw.idempotencyKey) {
      headers["X-Idempotency-Key"] = raw.idempotencyKey;
    }
    const init: RequestInit = { method, headers, body: raw.body };
    if (raw.signal) {
      init.signal = raw.signal;
    }

    let response: Response;
    try {
      response = await this.fetchImpl(this.url(path, raw.query), init);
    } catch (cause) {
      throw new NetworkError(`request to ${path} failed (offline, TLS, or CORS)`, cause);
    }

    const text = await response.text();
    const parsed = text ? safeJson(text) : undefined;
    if (!response.ok) {
      throw toError(response, parsed);
    }
    return parsed as T;
  }

  /**
   * Sends **binary** and reads a JSON reply — `POST /blobs`, whose body is the file's bytes rather than a document.
   * The JSON {@link request} cannot express this (it JSON-encodes its body) and {@link requestRaw} is string-only, so
   * bytes need their own door. Session, correlation and error mapping are identical.
   */
  async requestBytes<T>(
    method: string,
    path: string,
    raw: { body: Uint8Array; contentType?: string; query?: RequestOptions["query"]; signal?: AbortSignal },
  ): Promise<T> {
    const headers: Record<string, string> = {
      "X-Correlation-Id": this.correlationId(),
      "Content-Type": raw.contentType ?? "application/octet-stream",
    };
    if (this.session) {
      headers[SESSION_HEADER] = this.session;
    }
    const init: RequestInit = { method, headers, body: raw.body as BodyInit };
    if (raw.signal) {
      init.signal = raw.signal;
    }

    let response: Response;
    try {
      response = await this.fetchImpl(this.url(path, raw.query), init);
    } catch (cause) {
      throw new NetworkError(`request to ${path} failed (offline, TLS, or CORS)`, cause);
    }

    const text = await response.text();
    const parsed = text ? safeJson(text) : undefined;
    if (!response.ok) {
      throw toError(response, parsed);
    }
    return parsed as T;
  }

  /**
   * Reads a **binary** response — `GET /blobs/{hash}`, whose body is the file itself. A 404 resolves to `null`
   * rather than throwing, because "the server does not have this blob" is an answer an offline-first client acts on
   * (fall back to the local cache) rather than an error; every other non-2xx maps to the usual typed error.
   */
  async fetchBytes(path: string, options: { query?: RequestOptions["query"]; signal?: AbortSignal } = {}): Promise<Uint8Array | null> {
    const headers: Record<string, string> = { "X-Correlation-Id": this.correlationId() };
    if (this.session) {
      headers[SESSION_HEADER] = this.session;
    }
    const init: RequestInit = { method: "GET", headers };
    if (options.signal) {
      init.signal = options.signal;
    }

    let response: Response;
    try {
      response = await this.fetchImpl(this.url(path, options.query), init);
    } catch (cause) {
      throw new NetworkError(`request to ${path} failed (offline, TLS, or CORS)`, cause);
    }

    if (response.status === 404) {
      return null;
    }
    if (!response.ok) {
      const text = await response.text();
      throw toError(response, text ? safeJson(text) : undefined);
    }
    return new Uint8Array(await response.arrayBuffer());
  }
}

function safeJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return { error: text };
  }
}

function messageOf(parsed: unknown): string | undefined {
  return parsed && typeof parsed === "object" && "error" in parsed
    ? String((parsed as { error: unknown }).error)
    : undefined;
}

function toError(response: Response, parsed: unknown): VellumError {
  const status = response.status;
  const correlationId = response.headers.get("X-Correlation-Id") ?? undefined;
  const message = messageOf(parsed) ?? `${status} ${response.statusText}`;
  switch (status) {
    case 401:
      return new AuthError(message, status, correlationId);
    case 402: {
      const scope = response.headers.get("X-Quota-Scope") ?? undefined;
      return new QuotaError(message, status, scope, correlationId);
    }
    case 403:
      return new ForbiddenError(message, status, correlationId);
    case 404:
      return new NotFoundError(message, status, correlationId);
    case 409:
      return new ConflictError(message, status, correlationId);
    case 413:
      return new PayloadTooLargeError(message, status, correlationId);
    case 422:
      return new ValidationError(message, status, correlationId);
    case 423:
      return new LockUnavailableError(message, status, correlationId);
    case 429:
    case 503: {
      const header = response.headers.get("Retry-After");
      const retryAfter = header ? Number(header) : undefined;
      return new UnavailableError(message, status, Number.isFinite(retryAfter) ? retryAfter : undefined, correlationId);
    }
    default:
      return new VellumError(message, status, correlationId);
  }
}

function defaultCorrelationId(): string {
  const c = (globalThis as { crypto?: { randomUUID?: () => string } }).crypto;
  return c?.randomUUID ? c.randomUUID() : Math.random().toString(36).slice(2);
}
