import type { Realtime } from "../realtime.js";
import {
  backoffDelay,
  defaultScheduler,
  exhausted,
  type BackoffOptions,
  type ConnectionStatus,
  type Scheduler,
} from "./reconnect.js";

/** A best-effort notification that a project advanced to a new version (the SSE `data:` payload, spec §14.5). */
export interface VersionEvent {
  projectId: string;
  branch: string;
  version: string;
}

export interface VersionEventStreamOptions {
  /** Called for each version event — the browser engine drives an `update` from here (auto-update). */
  onEvent: (event: VersionEvent) => void;
  /** Called when the stream's connection state changes. */
  onStatus?: (status: ConnectionStatus) => void;
  /** Called on a connect failure or a malformed frame (best-effort; the stream keeps reconnecting). */
  onError?: (error: unknown) => void;
  backoff?: BackoffOptions;
  scheduler?: Scheduler;
}

/**
 * A resilient consumer of a project's version-event SSE stream (ADR 0015 phase 3). It opens the stream through
 * {@link Realtime.openVersionEvents} (which mints a fresh single-use ticket), delivers each parsed {@link VersionEvent}
 * to the listener, and — because the ticket is single-use, so native `EventSource` reconnect cannot work — reconnects
 * on a drop by minting a new ticket, with capped exponential backoff, until {@link close} or the retry budget is spent.
 * A single event after a gap is enough to trigger a full update, so commits missed during the gap are still caught up.
 */
export class VersionEventStream {
  private source: EventSource | null = null;
  private timer: unknown = null;
  private failures = 0;
  private closed = false;
  private readonly scheduler: Scheduler;

  private constructor(
    private readonly realtime: Realtime,
    private readonly projectId: string,
    private readonly options: VersionEventStreamOptions,
  ) {
    this.scheduler = options.scheduler ?? defaultScheduler;
  }

  /** Opens the stream and begins delivering events; reconnects automatically until {@link close}. */
  static open(realtime: Realtime, projectId: string, options: VersionEventStreamOptions): VersionEventStream {
    const stream = new VersionEventStream(realtime, projectId, options);
    void stream.connect(false);
    return stream;
  }

  /** Stops delivering and closes the underlying stream. Idempotent. */
  close(): void {
    this.closed = true;
    if (this.timer !== null) {
      this.scheduler.clearTimeout(this.timer);
      this.timer = null;
    }
    this.source?.close();
    this.source = null;
    this.status("closed");
  }

  private async connect(reconnecting: boolean): Promise<void> {
    if (this.closed) {
      return;
    }
    this.status(reconnecting ? "reconnecting" : "connecting");
    try {
      const source = await this.realtime.openVersionEvents(this.projectId);
      if (this.closed) {
        source.close();
        return;
      }
      this.source = source;
      source.onopen = () => {
        this.failures = 0; // a clean open resets the backoff
        this.status("open");
      };
      source.onmessage = (event) => this.deliver(event.data);
      source.onerror = () => this.scheduleReconnect();
    } catch (error) {
      this.options.onError?.(error);
      this.scheduleReconnect();
    }
  }

  private deliver(data: unknown): void {
    if (typeof data !== "string") {
      return;
    }
    try {
      const parsed = JSON.parse(data) as VersionEvent;
      if (parsed && typeof parsed.projectId === "string" && typeof parsed.version === "string") {
        this.options.onEvent(parsed);
      }
    } catch (error) {
      this.options.onError?.(error); // a malformed frame is dropped, not fatal
    }
  }

  private scheduleReconnect(): void {
    if (this.closed || this.timer !== null) {
      return; // shutting down, or a reconnect is already pending
    }
    this.source?.close();
    this.source = null;
    if (exhausted(this.failures, this.options.backoff)) {
      this.close(); // gave up after a prolonged outage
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
