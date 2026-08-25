/**
 * Typed errors mapped from the server's HTTP status codes (see `RepositoryHttpServer.statusFor`). Every rejection from
 * the transport is a {@link VellumError} subclass, so callers can branch on the failure kind rather than parse strings.
 */

/** Base class for every error surfaced by the client. Carries the HTTP status and the server's `{error}` message. */
export class VellumError extends Error {
  constructor(
    override message: string,
    readonly status: number,
    /** The `X-Correlation-Id` the server echoed, for cross-referencing server logs. */
    readonly correlationId?: string,
  ) {
    super(message);
    this.name = new.target.name;
  }
}

/** 401 — no/invalid/expired session. The client should re-authenticate (login) and retry. */
export class AuthError extends VellumError {}

/** 403 — the session is valid but lacks the required permission (e.g. READ/WRITE/ADMIN on the project). */
export class ForbiddenError extends VellumError {}

/** 404 — the addressed resource (project, version, …) does not exist. */
export class NotFoundError extends VellumError {}

/** 409 — an optimistic conflict: the commit base is stale, or a uniqueness/precondition failed. Update and retry. */
export class ConflictError extends VellumError {}

/** 402 — a quota was exhausted. {@link scope} names which budget (identity/tenant), from `X-Quota-Scope`. */
export class QuotaError extends VellumError {
  constructor(message: string, status: number, readonly scope?: string, correlationId?: string) {
    super(message, status, correlationId);
  }
}

/** 429 / 503 — rate-limited or overloaded/draining. {@link retryAfterSeconds} is the server's `Retry-After`, if given. */
export class UnavailableError extends VellumError {
  constructor(message: string, status: number, readonly retryAfterSeconds?: number, correlationId?: string) {
    super(message, status, correlationId);
  }
}

/** 422 — the server rejected a commit's model as invalid (a validation rule failed). Fix the model and retry. */
export class ValidationError extends VellumError {}

/** 423 — the project's `sync` lock is held by someone else. Retry after a backoff, or wait for release. */
export class LockUnavailableError extends VellumError {}

/** 413 — the request body exceeded the server's limit (e.g. a change package too large for one request). */
export class PayloadTooLargeError extends VellumError {}

/** A transport-level failure with no HTTP response — offline, DNS, TLS, or a CORS block. Status is 0. */
export class NetworkError extends VellumError {
  constructor(message: string, readonly cause?: unknown) {
    super(message, 0);
  }
}

/**
 * A **local** single-writer failure (status 0, no server involved): the workspace's durable store is already open in
 * another tab or worker of this origin. The OPFS pending log is backed by a synchronous access handle, which the browser
 * makes exclusive per file per origin — so a second live worker for the same workspace cannot acquire it. This is the
 * browser realization of the one-writer-per-workspace guarantee the {@link https Web Locks} name also expresses; unlike
 * the server's 423 {@link LockUnavailableError}, it is raised entirely client-side when the workspace is opened. A tab
 * that catches it should defer to the active tab (open read-only, or wait for the other tab to release) rather than
 * retry immediately. It survives the worker boundary by {@link name}, which the worker→main handshake preserves.
 */
export class WorkspaceBusyError extends VellumError {
  constructor(message: string, readonly cause?: unknown) {
    super(message, 0);
  }
}
