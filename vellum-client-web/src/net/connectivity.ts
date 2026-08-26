import { NetworkError } from "../errors.js";

/**
 * The browser client's single reachability signal (ADR 0016 phase 4) — the counterpart to the Java kit's
 * `ConnectivityMonitor`. It replaces the SPA's scattered per-call `catch (NetworkError)` with one explicit state the
 * UI can render and the sync loop can drive off: {@link Connectivity} `"online"` / `"offline"` / `"checking"`.
 *
 * <p><b>Passive-first, actively-confirming.</b> It learns from the real calls the app already makes —
 * {@link reportReachable} on any server response (a success *or* a domain error: the server answered),
 * {@link reportUnreachable} when a round trip could not complete — and {@link reportFailure} classifies a caught error
 * for you (a {@link NetworkError} means unreachable; any other {@link VellumError} means the server answered and merely
 * refused). It never busy-polls while healthy; it only *actively* confirms with {@link checkNow} (a readiness probe)
 * when in doubt. {@link observe} wraps a call so a promise's outcome updates the state automatically.
 *
 * <p>Framework-neutral and deterministically testable: drive it with the report/`checkNow` methods; a listener that
 * throws cannot break the monitor. Browser `online`/`offline` events are wired separately and opt-in via
 * {@link bindNavigatorConnectivity}, so the state logic needs no DOM.
 */
export type Connectivity = "online" | "offline" | "checking";

export type ConnectivityListener = (state: Connectivity) => void;

export class ConnectivityMonitor {
  private current: Connectivity;
  private readonly listeners = new Set<ConnectivityListener>();

  constructor(options: { initial?: Connectivity } = {}) {
    this.current = options.initial ?? "online";
  }

  /** The current reachability state. */
  state(): Connectivity {
    return this.current;
  }

  isOnline(): boolean {
    return this.current === "online";
  }

  isOffline(): boolean {
    return this.current === "offline";
  }

  /** A call reached the server (any response, even an error status) — proof it is reachable. */
  reportReachable(): void {
    this.transition("online");
  }

  /** A call could not complete a round trip to the server (a transport failure). */
  reportUnreachable(): void {
    this.transition("offline");
  }

  /**
   * Reports the outcome of a failed call, classifying it: a {@link NetworkError} (a transport failure, no server
   * response) marks the server **unreachable**; anything else — the server answered with a domain error — confirms it
   * is **reachable**.
   */
  reportFailure(error: unknown): void {
    if (error instanceof NetworkError) {
      this.reportUnreachable();
    } else {
      this.reportReachable();
    }
  }

  /**
   * Actively confirms reachability now: marks `"checking"`, runs `probe`, and settles `"online"` / `"offline"` by its
   * result (a thrown/rejected probe settles `"offline"`). Returns the resolved state. Used by a "Reconnect" action or a
   * heartbeat. A readiness probe is `() => client.readyz().then((r) => r.ready)` (see {@link readinessProbe}).
   */
  async checkNow(probe: () => Promise<boolean>): Promise<Connectivity> {
    this.transition("checking");
    let reachable: boolean;
    try {
      reachable = await probe();
    } catch {
      reachable = false;
    }
    this.transition(reachable ? "online" : "offline");
    return this.current;
  }

  /**
   * Wraps a client call so its outcome updates the state: resolves report reachable, rejections are classified by
   * {@link reportFailure}. Rethrows the original error, so it is transparent — `await monitor.observe(client.projects.list())`.
   */
  async observe<T>(call: Promise<T>): Promise<T> {
    try {
      const result = await call;
      this.reportReachable();
      return result;
    } catch (error) {
      this.reportFailure(error);
      throw error;
    }
  }

  /** Subscribes to state changes (fired only on an actual transition). Returns an unsubscribe function. */
  subscribe(listener: ConnectivityListener): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  private transition(next: Connectivity): void {
    if (this.current === next) return;
    this.current = next;
    for (const listener of this.listeners) {
      try {
        listener(next);
      } catch {
        /* a listener that throws cannot break the monitor */
      }
    }
  }
}

/** A readiness probe for {@link ConnectivityMonitor.checkNow} over a client's `GET /readyz` (unreachable ⇒ not ready). */
export function readinessProbe(client: { readyz(): Promise<{ ready: boolean }> }): () => Promise<boolean> {
  return () => client.readyz().then((r) => r.ready).catch(() => false);
}

/** The slice of the browser environment {@link bindNavigatorConnectivity} touches — injectable for tests. */
export interface ConnectivityEnvironment {
  target?: {
    addEventListener(type: string, listener: () => void): void;
    removeEventListener(type: string, listener: () => void): void;
  };
  navigator?: { onLine?: boolean };
}

/**
 * Wires a {@link ConnectivityMonitor} to the browser's `online`/`offline` events and seeds it from `navigator.onLine`
 * (opt-in, browser-only). The OS-level signal is a coarse hint — it says the *network* is up, not that the Vellum
 * server is reachable — so an `online` event triggers a {@link ConnectivityMonitor.checkNow} against `probe` (when
 * given) rather than blindly asserting online; an `offline` event reports unreachable directly. Returns an unsubscribe
 * function. Defaults `target` to `window` and `navigator` to the ambient one where present.
 */
export function bindNavigatorConnectivity(
  monitor: ConnectivityMonitor,
  probe?: () => Promise<boolean>,
  env: ConnectivityEnvironment = {},
): () => void {
  const g = globalThis as { window?: ConnectivityEnvironment["target"]; navigator?: { onLine?: boolean } };
  const target = env.target ?? g.window;
  const navigator = env.navigator ?? g.navigator;

  if (navigator && navigator.onLine === false) {
    monitor.reportUnreachable();
  }
  if (!target) {
    return () => {};
  }
  const onOnline = (): void => {
    if (probe) {
      void monitor.checkNow(probe);
    } else {
      monitor.reportReachable();
    }
  };
  const onOffline = (): void => monitor.reportUnreachable();
  target.addEventListener("online", onOnline);
  target.addEventListener("offline", onOffline);
  return () => {
    target.removeEventListener("online", onOnline);
    target.removeEventListener("offline", onOffline);
  };
}
