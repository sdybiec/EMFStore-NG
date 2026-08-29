import type { Realtime } from "../realtime.js";
import { VersionEventStream, type VersionEvent, type VersionEventStreamOptions } from "./events.js";
import type { UpdateOutcome } from "../runtime/workspace-host.js";
import type { ConnectionStatus } from "./reconnect.js";
import { DEFAULT_BRANCH } from "../branches.js";

/**
 * Auto-update — the phase-3 wiring that turns the realtime *consumption* layer into an *action* on the offline-first
 * engine (ADR 0015). A {@link VersionEventStream} tells the browser a project advanced to a new version; the
 * {@link AutoUpdater} responds by driving the engine's `update` (reconcile the server's changes into the local
 * workspace) — the browser equivalent of the RCP `AutoUpdater`. It runs entirely off the transpiled engine's `update`
 * verb, so it works the same whether the engine is the in-worker {@link WorkspaceHost} or the main-thread
 * {@link WorkspaceClient} proxy.
 *
 * <p>The event is only a *trigger*: a single event after a reconnect gap is enough to catch up all commits missed
 * during the gap, because `update` always reconciles to the current head. The updater therefore does not trust the
 * event's `version` as the thing to fetch — it just runs an `update` and lets the engine reconcile to head.
 */

/** The one engine verb {@link AutoUpdater} drives — satisfied by {@link WorkspaceHost} and by a {@link WorkspaceClient} adapter. */
export interface AutoUpdateTarget {
  update(policy: string): Promise<UpdateOutcome>;
}

export interface AutoUpdaterOptions {
  /** The engine to drive (`WorkspaceHost`, or a `WorkspaceClient` via {@link workspaceClientTarget}). */
  target: AutoUpdateTarget;
  /** Only events for this project trigger an update. */
  projectId: string;
  /** Only events for this branch trigger an update (an event with no branch is not filtered out). Defaults to {@link DEFAULT_BRANCH}. */
  branch?: string;
  /** The merge policy passed to `update`. Defaults to `"PreferLocal"`. */
  policy?: string;
  /** Called with the outcome of each update this updater runs (`event` is null for a manual {@link poke} / coalesced catch-up). */
  onUpdate?: (outcome: UpdateOutcome, event: VersionEvent | null) => void;
  /** Called if an `update` (or the admission gate) throws — best-effort; the updater keeps running. */
  onError?: (error: unknown) => void;
  /**
   * Admission gate (spec §10): return false to *defer* an auto-update — e.g. while the user is mid-edit and an
   * interrupting reconcile would be jarring. A deferred trigger is dropped, not queued; the next version event (or a
   * {@link poke}) re-tries. Defaults to always-admit (auto-update is safe: `update` reconciles incoming against local
   * pending edits rather than discarding them).
   */
  canUpdate?: () => boolean | Promise<boolean>;
  /** Called when {@link canUpdate} defers an event's update. */
  onDeferred?: (event: VersionEvent) => void;
}

/**
 * Drives an engine `update` in response to version events, with the guards a browser auto-update needs: it ignores
 * events for other projects/branches, de-duplicates the version it last reconciled to, and is **single-flight** —
 * never runs two updates at once, coalescing a burst of events (or events that arrive mid-update) into exactly one
 * trailing catch-up update. Feed it events with {@link notify} (or wire a stream via {@link startAutoUpdate}).
 */
export class AutoUpdater {
  private running = false;
  private queued = false;
  private closed = false;
  private lastVersion: string | null = null;

  constructor(private readonly options: AutoUpdaterOptions) {}

  private get branch(): string {
    return this.options.branch ?? DEFAULT_BRANCH;
  }
  private get policy(): string {
    return this.options.policy ?? "PreferLocal";
  }

  /** Feed a version event. Runs an `update` unless the event is for another project/branch or a version already reconciled. */
  notify(event: VersionEvent): void {
    if (this.closed) return;
    if (event.projectId !== this.options.projectId) return;
    if (event.branch && event.branch !== this.branch) return;
    if (event.version && event.version === this.lastVersion) return; // already caught up to this version
    void this.run(event);
  }

  /** Manually trigger an update (e.g. once on open, to catch up any commits missed before the stream connected). */
  poke(): void {
    if (this.closed) return;
    void this.run(null);
  }

  /** Stop triggering updates. Idempotent. Does not close any stream — {@link startAutoUpdate} owns that. */
  close(): void {
    this.closed = true;
  }

  private async run(trigger: VersionEvent | null): Promise<void> {
    if (this.running) {
      this.queued = true; // an update is in flight — coalesce into a single trailing catch-up
      return;
    }
    this.running = true;
    let event = trigger;
    try {
      do {
        this.queued = false;
        if (this.options.canUpdate && !(await this.options.canUpdate())) {
          if (event) this.options.onDeferred?.(event);
          return; // deferred by admission; a later event or poke() re-tries
        }
        const outcome = await this.options.target.update(this.policy);
        this.lastVersion = outcome.version;
        this.options.onUpdate?.(outcome, event);
        event = null; // a coalesced trailing run is a catch-up, not tied to one event
      } while (this.queued && !this.closed);
    } catch (error) {
      this.options.onError?.(error);
    } finally {
      this.running = false;
    }
  }
}

/** Adapts a worker {@link WorkspaceClient} (its `call`) to an {@link AutoUpdateTarget}, driving the worker-hosted `update`. */
export function workspaceClientTarget(client: {
  call<T = unknown>(method: string, ...args: unknown[]): Promise<T>;
}): AutoUpdateTarget {
  return { update: (policy: string) => client.call<UpdateOutcome>("update", policy) };
}

/** A running auto-update: the {@link AutoUpdater} and the {@link VersionEventStream} feeding it, with a single {@link close}. */
export interface RunningAutoUpdate {
  updater: AutoUpdater;
  stream: VersionEventStream;
  /** Closes both the updater and the stream. */
  close(): void;
}

/**
 * Opens a {@link VersionEventStream} for the project and wires it to a fresh {@link AutoUpdater}, so a remote commit
 * auto-updates the local workspace. This is the one call an app makes to turn on auto-update; `close()` tears down both.
 */
export function startAutoUpdate(
  realtime: Realtime,
  options: AutoUpdaterOptions & { onStatus?: (status: ConnectionStatus) => void },
): RunningAutoUpdate {
  const updater = new AutoUpdater(options);
  // Build the stream options without undefined keys (exactOptionalPropertyTypes).
  const streamOptions: VersionEventStreamOptions = { onEvent: (event) => updater.notify(event) };
  if (options.onStatus) streamOptions.onStatus = options.onStatus;
  if (options.onError) streamOptions.onError = options.onError;
  const stream = VersionEventStream.open(realtime, options.projectId, streamOptions);
  return {
    updater,
    stream,
    close: () => {
      updater.close();
      stream.close();
    },
  };
}
