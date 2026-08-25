import type { VellumTransport } from "./transport.js";

/**
 * A change package serialized to the wire (the output of the engine's `WireCodec.encodeChangePackage`). Opaque here —
 * the browser transport forwards it as the commit body and never inspects an operation's structure.
 */
export type WireChangePackage = unknown;
/** A commit log message serialized to the wire (`WireCodec.encodeLog`). Opaque. */
export type WireLogMessage = unknown;
/** The operations between two versions, serialized to the wire (`WireCodec.decodeOps` input). Opaque. */
export type WireOperations = unknown;
/** A `sync`-lock token as the server returned it (`WireCodec.decodeLock` input). Opaque; pass it back to release. */
export type WireLockToken = unknown;

/** The receipt a commit returns: the new version id, its branch, and its sequence number. */
export interface CommitReceipt {
  version: string;
  branch: string;
  sequence: number;
}

/**
 * A materialized checkout: the full project state at a version, as the server reconstructed it. `project` is an opaque
 * `WireCodec` project value the engine opens a workspace from; `version` is the head the state is anchored at.
 */
export interface CheckoutResult {
  project: unknown;
  version: string;
  branch: string;
}

/** Optional recorded metadata for a {@link RepositoryEndpoint.share}. */
export interface ShareOptions {
  /** The project's metamodel id (ADR 0008), stored opaquely; omit for a plain share. */
  metamodel?: string;
  /** The project's content-type (ADR 0014), stored opaquely; omit when none is recorded. */
  contentType?: string;
}

/** Options for a {@link RepositoryEndpoint.commit}. */
export interface CommitOptions {
  /**
   * A durable idempotency token (`X-Idempotency-Key`): retrying a commit with the same token after a lost response
   * returns the already-committed version instead of appending a duplicate (spec §14.3).
   */
  idempotencyKey?: string;
  /** Advisory lock-owner identity; superseded server-side by the authenticated session, so it is not sent. */
  owner?: string;
}

/**
 * The browser realization of the Java `RepositoryEndpoint` seam (ADR 0015 phase 2): the five server operations the
 * offline engine's synchronization loop drives — optimistic commit, head lookup, change fetch, and `sync` locking —
 * over the same dependency-free JSON/HTTP contract as `RepositoryHttpClient`. Built on the phase-1 {@link
 * VellumTransport}, so it carries the session and correlation headers and maps status codes to the typed error
 * hierarchy (a stale-base commit → `ConflictError`, a held lock → `LockUnavailableError`).
 *
 * <p>Payloads that carry model operations — the change package, the log, the returned operations and lock token — are
 * **opaque wire values** the transpiled engine produces and consumes via `WireCodec`; this client forwards them and
 * only handles the HTTP mechanics, so it needs no knowledge of an operation's structure.
 *
 * <p>This is the buffered (single-body) commit path, protocol-correct for any size. The desktop client additionally
 * streams very large change packages as NDJSON to bound memory; that is a later optimization here — the buffered path
 * behaves identically on the wire for typical sizes.
 */
export class RepositoryEndpoint {
  constructor(private readonly transport: VellumTransport) {}

  /**
   * Optimistic commit onto `branch` at `expectedBase` (`POST /projects/{id}/commit`). A stale base is rejected with a
   * {@link import("./errors.js").ConflictError}. Returns the new version's {@link CommitReceipt}.
   */
  async commit(
    projectId: string,
    branch: string,
    expectedBase: string,
    changePackage: WireChangePackage,
    log: WireLogMessage,
    options: CommitOptions = {},
  ): Promise<CommitReceipt> {
    return this.transport.request<CommitReceipt>("POST", `/projects/${seg(projectId)}/commit`, {
      query: { branch },
      body: { expectedBase, changePackage, log },
      ...(options.idempotencyKey ? { idempotencyKey: options.idempotencyKey } : {}),
    });
  }

  /**
   * Creates a new project on the server from an initial state (`POST /projects/{id}/share`): the opaque `WireCodec`
   * `initial` project and its `log` become the project's first version. Returns that version's {@link CommitReceipt}.
   * `options.metamodel` / `options.contentType` record the project's metamodel id (ADR 0008) / content-type (ADR 0014).
   */
  async share(
    projectId: string,
    branch: string,
    initial: unknown,
    log: WireLogMessage,
    options: ShareOptions = {},
  ): Promise<CommitReceipt> {
    return this.transport.request<CommitReceipt>("POST", `/projects/${seg(projectId)}/share`, {
      query: { branch },
      body: {
        initial,
        log,
        ...(options.metamodel !== undefined ? { metamodel: options.metamodel } : {}),
        ...(options.contentType !== undefined ? { contentType: options.contentType } : {}),
      },
    });
  }

  /**
   * Materializes the project's current state on `branch` (`GET /projects/{id}/checkout`): the full `WireCodec` project
   * plus the head version it is anchored at. This is what a fresh browser checkout opens its local workspace from.
   */
  async checkout(projectId: string, branch: string): Promise<CheckoutResult> {
    return this.transport.request<CheckoutResult>("GET", `/projects/${seg(projectId)}/checkout`, { query: { branch } });
  }

  /**
   * Materializes the project's state at a specific past `version` (`GET /projects/{id}/checkoutVersion`): the full
   * `WireCodec` project as it was at that version. Like {@link checkout} but pinned to a version rather than head.
   */
  async checkoutVersion(projectId: string, version: string): Promise<CheckoutResult> {
    return this.transport.request<CheckoutResult>("GET", `/projects/${seg(projectId)}/checkoutVersion`, {
      query: { version },
    });
  }

  /** The current head version id of `branch` (`GET /projects/{id}/head`). */
  async headOf(projectId: string, branch: string): Promise<string> {
    const resp = await this.transport.request<{ version: string }>("GET", `/projects/${seg(projectId)}/head`, {
      query: { branch },
    });
    return resp.version;
  }

  /** The operations between two versions, oldest first, as an opaque wire value (`GET /projects/{id}/changes`). */
  async getChanges(projectId: string, from: string, to: string): Promise<WireOperations> {
    const resp = await this.transport.request<{ operations: WireOperations }>(
      "GET",
      `/projects/${seg(projectId)}/changes`,
      { query: { from, to } },
    );
    return resp.operations ?? [];
  }

  /**
   * Acquires the project's `sync` lock (`POST /projects/{id}/lock`), held under the authenticated session identity.
   * A lock held by someone else is rejected with a {@link import("./errors.js").LockUnavailableError}. Returns the
   * opaque token to pass to {@link releaseLock}.
   */
  async acquireLock(projectId: string, _owner?: string): Promise<WireLockToken> {
    const resp = await this.transport.request<{ token: WireLockToken }>("POST", `/projects/${seg(projectId)}/lock`, {
      body: {},
    });
    return resp.token;
  }

  /** Releases a previously acquired `sync` lock (`POST /projects/{id}/unlock`). */
  async releaseLock(projectId: string, token: WireLockToken): Promise<void> {
    await this.transport.request("POST", `/projects/${seg(projectId)}/unlock`, { body: { token } });
  }
}

/** URL-encodes one path segment (a project id may contain characters needing escaping). */
function seg(value: string): string {
  return encodeURIComponent(value);
}
