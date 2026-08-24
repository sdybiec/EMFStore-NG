import type { Realtime } from "../realtime.js";
import {
  backoffDelay,
  defaultScheduler,
  exhausted,
  type BackoffOptions,
  type ConnectionStatus,
  type Scheduler,
} from "./reconnect.js";

/** One peer in a `present` snapshot: who is editing which structure node, since when (ISO-8601). */
export interface Peer {
  user: string;
  node: string;
  since: string;
}

/** The presence wire frames (PresenceCodec): `announce`/`withdraw`/`ping` out, `present`/`pong` in. */
type OutboundFrame =
  | { t: "announce"; node: string; since: string }
  | { t: "withdraw" }
  | { t: "ping" };
type InboundFrame = { t: "present"; peers: Peer[] } | { t: "pong" };

export interface PresenceSessionOptions {
  /** Called with the full peer snapshot on every change — the "also here" decoration renders from this. */
  onPeers: (peers: Peer[]) => void;
  onStatus?: (status: ConnectionStatus) => void;
  onError?: (error: unknown) => void;
  backoff?: BackoffOptions;
  scheduler?: Scheduler;
  /** A clock for the default `since` timestamp (injectable for tests); defaults to the host clock. */
  now?: () => string;
}

const WEBSOCKET_OPEN = 1;

/**
 * A resilient consumer of a project's presence WebSocket (ADR 0015 phase 3). It opens the socket through
 * {@link Realtime.openPresence} (fresh single-use ticket), tracks the live peer snapshot for the "also here"
 * decoration, and reconnects on a drop by minting a new ticket with capped backoff. Presence is advisory: a send while
 * disconnected is dropped, and on reconnect the session **re-announces** the local position so the peer view is
 * restored. `withdraw` and a clean {@link close} both drop the local presence.
 */
export class PresenceSession {
  private socket: WebSocket | null = null;
  private timer: unknown = null;
  private failures = 0;
  private closed = false;
  private lastPeers: Peer[] = [];
  private localAnnounce: { node: string; since: string } | null = null;
  private readonly scheduler: Scheduler;
  private readonly now: () => string;

  private constructor(
    private readonly realtime: Realtime,
    private readonly projectId: string,
    private readonly options: PresenceSessionOptions,
  ) {
    this.scheduler = options.scheduler ?? defaultScheduler;
    this.now = options.now ?? (() => new Date().toISOString());
  }

  /** Opens the presence channel and begins tracking peers; reconnects automatically until {@link close}. */
  static open(realtime: Realtime, projectId: string, options: PresenceSessionOptions): PresenceSession {
    const session = new PresenceSession(realtime, projectId, options);
    void session.connect(false);
    return session;
  }

  /** Announces the local editing position (a structure-node id). Re-sent automatically after a reconnect. */
  announce(node: string, since: string = this.now()): void {
    this.localAnnounce = { node, since };
    this.send({ t: "announce", node, since });
  }

  /** Drops the local presence (the channel stays open). */
  withdraw(): void {
    this.localAnnounce = null;
    this.send({ t: "withdraw" });
  }

  /** Sends a keepalive ping. */
  ping(): void {
    this.send({ t: "ping" });
  }

  /** The last-known peer snapshot — what the "also here" decoration reads. */
  peers(): Peer[] {
    return [...this.lastPeers];
  }

  /** Withdraws and closes the channel. Idempotent. */
  close(): void {
    this.closed = true;
    if (this.timer !== null) {
      this.scheduler.clearTimeout(this.timer);
      this.timer = null;
    }
    this.localAnnounce = null;
    this.socket?.close();
    this.socket = null;
    this.status("closed");
  }

  private async connect(reconnecting: boolean): Promise<void> {
    if (this.closed) {
      return;
    }
    this.status(reconnecting ? "reconnecting" : "connecting");
    try {
      const socket = await this.realtime.openPresence(this.projectId);
      if (this.closed) {
        socket.close();
        return;
      }
      this.socket = socket;
      socket.onopen = () => {
        this.failures = 0;
        this.status("open");
        if (this.localAnnounce) {
          this.send({ t: "announce", ...this.localAnnounce }); // re-announce on the fresh socket
        }
      };
      socket.onmessage = (event) => this.receive(event.data);
      socket.onerror = () => this.scheduleReconnect();
      socket.onclose = () => this.scheduleReconnect();
    } catch (error) {
      this.options.onError?.(error);
      this.scheduleReconnect();
    }
  }

  private receive(data: unknown): void {
    if (typeof data !== "string") {
      return;
    }
    try {
      const frame = JSON.parse(data) as InboundFrame;
      if (frame && frame.t === "present" && Array.isArray(frame.peers)) {
        this.lastPeers = frame.peers;
        this.options.onPeers(this.peers());
      }
    } catch (error) {
      this.options.onError?.(error);
    }
  }

  private send(frame: OutboundFrame): void {
    const socket = this.socket;
    if (socket && socket.readyState === WEBSOCKET_OPEN) {
      socket.send(JSON.stringify(frame));
    }
    // else: advisory — dropped; the reconnect's re-announce restores the view
  }

  private scheduleReconnect(): void {
    if (this.closed || this.timer !== null) {
      return;
    }
    this.socket?.close();
    this.socket = null;
    if (exhausted(this.failures, this.options.backoff)) {
      this.close();
      return;
    }
    const delay = backoffDelay(this.failures, this.options.backoff);
    this.failures += 1;
    this.status("reconnecting");
    this.timer = this.scheduler.setTimeout(() => {
      this.timer = null;
      void this.connect(true);
    }, delay);
  }

  private status(status: ConnectionStatus): void {
    this.options.onStatus?.(status);
  }
}
