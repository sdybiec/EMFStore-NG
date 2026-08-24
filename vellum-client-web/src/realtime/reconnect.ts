/**
 * Reconnect pacing for the browser realtime channels (ADR 0015 phase 3). The desktop client's SSE/WebSocket reconnect
 * runs on daemon threads with `Thread.sleep`; the browser rewrite schedules the next attempt on a timer. Crucially, a
 * Vellum stream ticket is **single-use**, so a browser `EventSource`/`WebSocket` cannot use its native auto-reconnect
 * (that would replay a spent ticket and 401) — each reconnect mints a fresh ticket, which is why these consumers manage
 * their own loop rather than leaning on the platform's.
 */

/** The subset of the timer API the reconnect loops use — injectable so tests drive reconnects without real time. */
export interface Scheduler {
  setTimeout(handler: () => void, ms: number): unknown;
  clearTimeout(handle: unknown): void;
}

/** The host timer, used when no scheduler is injected. */
export const defaultScheduler: Scheduler = {
  setTimeout: (handler, ms) => (globalThis as { setTimeout: (h: () => void, ms: number) => unknown }).setTimeout(handler, ms),
  clearTimeout: (handle) => (globalThis as { clearTimeout: (h: unknown) => void }).clearTimeout(handle),
};

export interface BackoffOptions {
  /** First backed-off delay, doubling each further consecutive failure (default 500ms). */
  baseMillis?: number;
  /** Cap on the delay (default 30s). */
  maxMillis?: number;
  /** Give up after this many consecutive failures (default 10). */
  maxAttempts?: number;
}

/**
 * The delay before the next reconnect after `failures` consecutive failures: the first reconnect is immediate (0ms),
 * then capped exponential backoff — mirroring the desktop `RepositoryHttpClient`'s 500ms→30s schedule.
 */
export function backoffDelay(failures: number, options: BackoffOptions = {}): number {
  const base = options.baseMillis ?? 500;
  const max = options.maxMillis ?? 30_000;
  if (failures <= 0) {
    return 0; // immediate first retry
  }
  return Math.min(base * 2 ** Math.min(failures - 1, 6), max);
}

/** Whether the loop has exhausted its retry budget. */
export function exhausted(failures: number, options: BackoffOptions = {}): boolean {
  return failures >= (options.maxAttempts ?? 10);
}

/** The lifecycle state a realtime consumer reports to {@link ConnectionStatus} listeners. */
export type ConnectionStatus = "connecting" | "open" | "reconnecting" | "closed";
