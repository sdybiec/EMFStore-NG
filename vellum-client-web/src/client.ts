import { AclGateway, HistoryGateway, RepositoryGateway } from "./gateways.js";
import { ConformanceGateway } from "./conformance.js";
import { MetamodelGateway } from "./metamodels.js";
import { Realtime, type RealtimeOptions } from "./realtime.js";
import { RepositoryEndpoint } from "./endpoint.js";
import { transportBlobs, type BlobTransport } from "./files/blob-transport.js";
import { UnavailableError } from "./errors.js";
import { VellumTransport, type TransportOptions } from "./transport.js";

export interface VellumClientOptions extends Omit<TransportOptions, "baseUrl">, RealtimeOptions {}

export interface Readiness {
  ready: boolean;
  [key: string]: unknown;
}

/**
 * The Vellum browser client — the framework-neutral façade over the online JSON API (ADR 0015 phase 1). Mirrors the
 * headless Java `WorkspaceSdk` shape so the mental model transfers: `open` → `login` → drive the gateways (`projects`,
 * `acl`, `history`) and the `realtime` channels. Holds the session; every gateway call carries it automatically.
 *
 * <p>This is the online-mostly baseline: it talks to the server for every operation. Offline-first (a local operation
 * log, merge, and outbox) is layered on in a later phase; this façade's surface is designed to absorb it without a
 * breaking change.
 */
export class VellumClient {
  readonly transport: VellumTransport;
  readonly projects: RepositoryGateway;
  readonly acl: AclGateway;
  readonly history: HistoryGateway;
  /** The schema surface (ADR 0008): this project's `.ecore` content, and the server-wide metamodel catalog. */
  readonly metamodels: MetamodelGateway;
  /**
   * The schema as **data** (§14.1, ADR 0019 slice 6) — the projection the server's own validator enforces, which
   * {@link ConformanceValidator} hands to the transpiled engine. Beside `metamodels` rather than inside it
   * because the two serve different things: that one serves `.ecore` bytes the browser cannot parse, this one
   * serves the form it can actually use.
   */
  readonly conformance: ConformanceGateway;
  readonly realtime: Realtime;
  /** The sync-protocol endpoint (commit / head / changes / locking) the offline engine drives. */
  readonly endpoint: RepositoryEndpoint;
  /** Blob bytes for file attachments (spec §14.6) — the seam an {@link AttachmentService} is built on. */
  readonly blobs: BlobTransport;

  private constructor(transport: VellumTransport, realtime: RealtimeOptions) {
    this.transport = transport;
    this.projects = new RepositoryGateway(transport);
    this.acl = new AclGateway(transport);
    this.history = new HistoryGateway(transport);
    this.metamodels = new MetamodelGateway(transport);
    this.conformance = new ConformanceGateway(transport);
    this.realtime = new Realtime(transport, realtime);
    this.endpoint = new RepositoryEndpoint(transport);
    this.blobs = transportBlobs(transport);
  }

  /** Opens a client against a server `baseUrl` (e.g. `https://vellum.example`). Does not connect until you `login`. */
  static open(baseUrl: string, options: VellumClientOptions = {}): VellumClient {
    const transportOptions: TransportOptions = { baseUrl };
    if (options.fetch) transportOptions.fetch = options.fetch;
    if (options.correlationId) transportOptions.correlationId = options.correlationId;
    return new VellumClient(new VellumTransport(transportOptions), {
      ...(options.eventSourceFactory ? { eventSourceFactory: options.eventSourceFactory } : {}),
      ...(options.webSocketFactory ? { webSocketFactory: options.webSocketFactory } : {}),
    });
  }

  /** Authenticates and stores the session (`POST /login`). Returns the session id. */
  async login(username: string, password: string): Promise<string> {
    const resp = await this.transport.request<{ sessionId: string }>("POST", "/login", {
      body: { username, password },
    });
    this.transport.setSession(resp.sessionId);
    return resp.sessionId;
  }

  /** Ends the session (`POST /logout`) and clears it locally. Best-effort — a network failure still clears locally. */
  async logout(): Promise<void> {
    try {
      if (this.transport.currentSession()) {
        await this.transport.request("POST", "/logout");
      }
    } finally {
      this.transport.setSession(null);
    }
  }

  /** Adopts an existing session id (e.g. restored from a prior page load), without a fresh login. */
  useSession(sessionId: string | null): void {
    this.transport.setSession(sessionId);
  }

  /** The current session id, or null when not logged in. */
  session(): string | null {
    return this.transport.currentSession();
  }

  /** The server base URL this client targets (no trailing slash) — e.g. to configure the offline engine worker. */
  baseUrl(): string {
    return this.transport.target();
  }

  /** Server readiness (`GET /readyz`, unauthenticated). A 503 (not ready / draining) resolves to `{ready:false}`. */
  async readyz(): Promise<Readiness> {
    try {
      return await this.transport.request<Readiness>("GET", "/readyz");
    } catch (error) {
      if (error instanceof UnavailableError) {
        return { ready: false };
      }
      throw error;
    }
  }
}
