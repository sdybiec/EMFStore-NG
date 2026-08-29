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

/**
 * A **terminal notice** the server sends before ending a stream, as a named SSE event.
 *
 * The two are not interchangeable, and the server spends a separate frame on each because the client's correct
 * response differs:
 *
 * - `"revoked"` — READ on this project was taken away. Definitive: reconnecting re-runs the authorization gate and
 *   is denied, so the right response is to stop and tell the user their access changed.
 * - `"expired"` — the session behind the stream is no longer valid. The right response is to re-authenticate and
 *   resubscribe; reconnecting with the same dead session cannot succeed.
 *
 * Either way the stream stops rather than reconnecting, because in both cases the retry would fail for a reason a
 * retry cannot fix. Before this existed both frames reached nobody: they are *named* events, which the platform
 * delivers to `addEventListener` and never to `onmessage`, and only `onmessage` was wired. The stream would then see
 * the server hang up, read it as a transient drop, and burn its whole backoff schedule against a server that had
 * already said "stop" — while the app was told nothing at all.
 */
export type StreamNotice = "revoked" | "expired";

export interface VersionEventStreamOptions {
  /** Called for each version event — the browser engine drives an `update` from here (auto-update). */
  onEvent: (event: VersionEvent) => void;
  /**
   * Called when the server ends the stream deliberately — see {@link StreamNotice}. The stream is closed by the time
   * this returns; an app re-authenticates on `"expired"` and surfaces the access change on `"revoked"`.
   */
  onNotice?: (notice: StreamNotice, detail: { reason?: string }) => void;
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
      // Named events, which never reach `onmessage`. Both are terminal, so neither schedules a reconnect.
      source.addEventListener("revoked", (event) => this.notice("revoked", event));
      source.addEventListener("expired", (event) => this.notice("expired", event));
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

  /**
   * Handles a terminal notice: tell the app which one it was, then stop.
   *
   * Closing *before* the callback matters — an `onerror` follows the frame as the server ends the stream, and a
   * still-open stream would schedule a reconnect underneath the app's handler.
   */
  private notice(notice: StreamNotice, event: unknown): void {
    if (this.closed) {
      return;
    }
    const data = (event as { data?: unknown } | null)?.data;
    let detail: { reason?: string } = {};
    if (typeof data === "string" && data.length > 0) {
      try {
        detail = JSON.parse(data) as { reason?: string };
      } catch {
        detail = {}; // the notice is what matters; a malformed body does not make it less terminal
      }
    }
    this.close();
    this.options.onNotice?.(notice, detail);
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
