/**
 * How the browser client waits before asking again after the server refuses a commit — the browser sibling of the
 * Java tier's `SyncRetry`, and shaped by the same measurements.
 *
 * <h2>Why this is not the reconnect backoff</h2>
 * `realtime/reconnect.ts` already paces something, and reusing it here would be wrong twice over. It counts its
 * budget in **attempts**, and its first delay is 500 ms. Both are right for a dropped stream and wrong for a
 * contended commit:
 *
 * - **An attempt cap is calibrated against how long an attempt takes**, which is a property of the datastore
 *   rather than of the client. The Java benchmark found a flat 50-attempt budget that was ample against an
 *   in-memory store silently losing commits against a durable one, where a single contended commit costs tens of
 *   milliseconds. A real client retries until it succeeds or its user stops caring, and that is a **duration**.
 * - **500 ms is a century** for a race that is usually uncontended. The first retry has to be fast enough to win
 *   an ordinary race; the ceiling has to be low enough that a client which waited its turn is not still idle when
 *   the project frees up.
 *
 * <h2>Why the wait exists at all</h2>
 * A retry loop with no delay is not a retry loop, it is a spin. Measured over 100 clients on one project, the
 * no-wait shape produced **98 of 100 clients landing nothing**: each client's retry was invalidated by whichever
 * peer won the race, and every client re-asked instantly. With the backoff below, every client landed every edit.
 * Jitter is what keeps clients refused at the same moment from waking at the same moment and colliding again.
 *
 * <p>The findings and their measurements are recorded in
 * [benchmark-harness-failure-shapes.md](../../../docs/design/benchmark-harness-failure-shapes.md) §1 and §3.
 *
 * <h2>What this deliberately does not do</h2>
 * It does not decide whether retrying is *safe*, or what to do before the next attempt. A refused optimistic
 * commit must re-read head and re-merge first — unless it was refused for a held lock, in which case re-reading
 * head is a round trip that returns `UP_TO_DATE` and changes nothing. That is the caller's decision;
 * `WorkspaceHost.commitWithRebase` makes it. This type owns the waiting only.
 */

/** Waits out a delay. Injectable so a test can assert the schedule without spending it. */
export type Sleeper = (millis: number) => Promise<void>;

export interface SyncRetryOptions {
  /** How long to keep retrying before giving up (default 30 s). */
  deadlineMillis?: number;
  /** First backed-off delay, doubling on each further wait (default 5 ms). */
  minBackoffMillis?: number;
  /** Ceiling on the backed-off delay, before jitter (default 500 ms). */
  maxBackoffMillis?: number;
  /** A hard attempt cap on top of the deadline; 0 (the default) means the deadline alone bounds the loop. */
  maxAttempts?: number;
  /** Substitutes the wait. */
  sleep?: Sleeper;
  /** Substitutes the clock, so a test can exhaust a deadline without waiting for it. */
  now?: () => number;
  /** Substitutes the jitter source, so a test can assert an exact schedule. */
  random?: () => number;
}

const DEFAULTS = { deadlineMillis: 30_000, minBackoffMillis: 5, maxBackoffMillis: 500, maxAttempts: 0 };

/** A retry *policy* — immutable, shareable, and turned into a per-operation counter by {@link begin}. */
export class SyncRetry {
  private constructor(private readonly options: Required<Omit<SyncRetryOptions, "sleep" | "now" | "random">> &
    Pick<SyncRetryOptions, "sleep" | "now" | "random">) {}

  /**
   * Keep trying for 30 seconds, backing off from 5 ms to 500 ms with jitter.
   *
   * <p>The deadline is what a user will plausibly wait for a save — the one value here that is a product decision
   * rather than a finding. The backoff bounds come from the measurements above.
   */
  static defaults(options: SyncRetryOptions = {}): SyncRetry {
    return new SyncRetry({ ...DEFAULTS, ...options });
  }

  /**
   * A fixed number of immediate retries with no delay — the shape `commitWithRebase` had before this type existed.
   *
   * <p>Kept reachable, and **named**, so that choosing it is deliberate rather than inherited. It is the shape
   * measured at 98 clients in 100 landing nothing under contention; prefer {@link defaults} unless you know this
   * project has one writer.
   */
  static immediateAttempts(attempts: number, options: SyncRetryOptions = {}): SyncRetry {
    return new SyncRetry({
      ...DEFAULTS,
      ...options,
      deadlineMillis: Number.POSITIVE_INFINITY,
      minBackoffMillis: 0,
      maxBackoffMillis: 0,
      maxAttempts: attempts,
    });
  }

  /** A fresh attempt counter and clock for one logical operation. */
  begin(): SyncBudget {
    return new SyncBudget(this.options);
  }
}

/**
 * One operation's remaining time and attempts.
 *
 * <p>Stateful and single-use by design: the backoff has to grow across the attempts of *one* push and start again
 * for the next. A shared, resettable counter is how a second caller inherits the first's exhausted budget.
 */
export class SyncBudget {
  private readonly startedAt: number;
  private readonly sleep: Sleeper;
  private readonly now: () => number;
  private readonly random: () => number;
  private nextBackoffMillis: number;
  private made = 0;

  constructor(private readonly options: Required<Omit<SyncRetryOptions, "sleep" | "now" | "random">> &
    Pick<SyncRetryOptions, "sleep" | "now" | "random">) {
    this.now = options.now ?? (() => Date.now());
    this.sleep = options.sleep ?? ((ms) => new Promise((resolve) => setTimeout(resolve, ms)));
    this.random = options.random ?? Math.random;
    this.startedAt = this.now();
    this.nextBackoffMillis = Math.max(0, options.minBackoffMillis);
  }

  /** Whether another attempt is allowed. Checked *before* attempting, not after failing. */
  mayAttempt(): boolean {
    if (this.options.maxAttempts > 0 && this.made >= this.options.maxAttempts) {
      return false;
    }
    return this.elapsedMillis() < this.options.deadlineMillis;
  }

  /** Records that an attempt is being made. */
  attempted(): void {
    this.made += 1;
  }

  /** Waits before the next attempt, growing the delay and spreading it with jitter. */
  pause(): Promise<void> {
    return this.pauseAtMost(undefined);
  }

  /**
   * {@link pause}, but never sleeping longer than `capMillis`.
   *
   * <p>For a caller that has learned something about when waiting stops being useful — a lock's remaining lease is
   * the case this exists for. The cap only ever **shortens** a wait; it is deliberately not a floor, because the
   * event that normally ends the wait (the holder releasing) happens long before any such deadline. A lock is held
   * for a measured p95 of 1 ms against a 30 s lease, so a caller that slept to the deadline would miss the moment
   * it was waiting for by four orders of magnitude.
   *
   * <p>The backoff still grows on a capped pause: the cap is a fact about the world, not about how hard this
   * caller has been trying, and letting it reset the schedule would make a contended client more aggressive
   * exactly when it has learned it is blocked.
   */
  async pauseAtMost(capMillis?: number): Promise<void> {
    if (this.nextBackoffMillis <= 0) {
      return; // the immediate-attempts shape: no wait, and none to grow
    }
    // Spread over [backoff, 2 * backoff]. `Math.random()` is [0, 1) so the clamp is unreachable in production; it is
    // there because the source is injectable, and an injected 1 must not push the delay past the documented range.
    const spread = Math.min(this.nextBackoffMillis, Math.floor(this.random() * (this.nextBackoffMillis + 1)));
    let jittered = this.nextBackoffMillis + spread;
    if (capMillis !== undefined) {
      jittered = Math.min(jittered, Math.max(0, capMillis));
    }
    await this.sleep(jittered);
    this.nextBackoffMillis = Math.min(Math.max(1, this.options.maxBackoffMillis), this.nextBackoffMillis * 2);
  }

  /** Attempts made so far — carried into the give-up report, so a reader knows what was tried. */
  get attempts(): number {
    return this.made;
  }

  /** Wall-clock time this operation has been trying for. */
  elapsedMillis(): number {
    return this.now() - this.startedAt;
  }
}
