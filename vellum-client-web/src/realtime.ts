import type { VellumTransport } from "./transport.js";
import type { StreamTicket } from "./types.js";

/** Opens an SSE stream. Defaults to the browser's `EventSource`; injectable for tests / non-browser hosts. */
export type EventSourceFactory = (url: string) => EventSource;
/** Opens a WebSocket. Defaults to the browser's `WebSocket`; injectable for tests / non-browser hosts. */
export type WebSocketFactory = (url: string) => WebSocket;

export interface RealtimeOptions {
  eventSourceFactory?: EventSourceFactory;
  webSocketFactory?: WebSocketFactory;
}

/**
 * The realtime channels — version-event SSE and presence WebSocket — authenticated with a short-lived stream ticket
 * (ADR 0015 phases 0.2-0.4), because a browser `EventSource`/`WebSocket` cannot send the `X-Session-Id` header. Each
 * `open*` call mints a fresh ticket (`POST /stream-tickets`) and connects with `?ticket=`, so the durable session id
 * never appears in a URL.
 */
export class Realtime {
  constructor(
    private readonly transport: VellumTransport,
    private readonly options: RealtimeOptions = {},
  ) {}

  /** Mints a stream ticket, optionally bound to `projectId` (`POST /stream-tickets`). */
  async mintTicket(projectId?: string): Promise<StreamTicket> {
    return this.transport.request<StreamTicket>("POST", "/stream-tickets", {
      body: projectId ? { projectId } : {},
    });
  }

  /** Opens the version-event SSE stream for `projectId`, authenticated with a freshly-minted ticket. */
  async openVersionEvents(projectId: string): Promise<EventSource> {
    const { ticket } = await this.mintTicket(projectId);
    const url = this.transport.url(`/projects/${encodeURIComponent(projectId)}/events`, { ticket });
    return this.eventSourceFactory()(url);
  }

  /** Opens the presence WebSocket for `projectId`, authenticated with a freshly-minted ticket. */
  async openPresence(projectId: string): Promise<WebSocket> {
    const { ticket } = await this.mintTicket(projectId);
    const httpUrl = this.transport.url(`/presence/${encodeURIComponent(projectId)}`, { ticket });
    return this.webSocketFactory()(toWebSocketUrl(httpUrl));
  }

  private eventSourceFactory(): EventSourceFactory {
    const injected = this.options.eventSourceFactory;
    if (injected) return injected;
    const Ctor = (globalThis as { EventSource?: new (url: string) => EventSource }).EventSource;
    if (!Ctor) throw new Error("no EventSource available — pass eventSourceFactory");
    return (url) => new Ctor(url);
  }

  private webSocketFactory(): WebSocketFactory {
    const injected = this.options.webSocketFactory;
    if (injected) return injected;
    const Ctor = (globalThis as { WebSocket?: new (url: string) => WebSocket }).WebSocket;
    if (!Ctor) throw new Error("no WebSocket available — pass webSocketFactory");
    return (url) => new Ctor(url);
  }
}

/** Rewrites an `http(s)://` URL to the `ws(s)://` scheme the WebSocket API requires. */
export function toWebSocketUrl(httpUrl: string): string {
  return httpUrl.replace(/^http/, "ws");
}
