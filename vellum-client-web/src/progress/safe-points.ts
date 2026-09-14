/**
 * Where a long browser operation may be stopped — the browser tier's half of the client's cancellation design.
 *
 * ## The design is shared; the mechanism is not
 *
 * `docs/design/client-progress-and-cancellation.md` §4 chooses *cancel at declared safe points only* and *cancel
 * means abandon the wait*, and both survive the crossing intact: stopping is offered at a closed set of points
 * where it costs nothing, it undoes nothing, and it **throws**, so the whole operation stops rather than the one
 * loop that noticed.
 *
 * What does not cross is the Java tier's `Cancellation` interface, and deliberately. The browser already has a
 * cancellation primitive that every fetch-based API in this client takes — `AbortSignal` — and transliterating a
 * Java seam next to it would give an app two ways to stop things, one of which composes with `AbortSignal.any`,
 * `AbortSignal.timeout` and `fetch`, and one of which does not. §5's rule against growing a second progress
 * vocabulary is about words; this is the same rule about types.
 *
 * ## What the platform does not give, and this adds
 *
 * An `AbortError` says *stopped*. It does not say **what is now true**, and §4's whole argument is that a stop the
 * user cannot trust is worse than no stop at all. So each safe point carries the sentence a frontend shows, and
 * the words are the Java enum's, checked by `SafePointsAreDeclaredTest`: a support engineer reading a browser
 * message and a workbench message about the same situation must not have to learn two vocabularies.
 *
 * The thrown error is named `AbortError` for the same reason the type is not `Cancellation`. Browser code branches
 * on `err.name === "AbortError"` because `DOMException` cannot usefully be subclassed, so anything written against
 * the platform keeps working; anything that wants more checks `instanceof OperationAbandonedError` and reads
 * {@link OperationAbandonedError.safePoint}.
 *
 * ## What is not a safe point
 *
 * A dispatched request. Once a commit is on the wire this is the ack-lost case the idempotent commit token exists
 * to survive: stopping undoes nothing, it only stops listening, and the next sync discovers what actually
 * happened. Offering a stop there is offering to lie about it.
 */

/**
 * The declared points, and the only ones. Adding an entry is an edit to this object, which is where someone asks
 * whether stopping there is actually free — and `SafePointsAreDeclaredTest` requires the Java tier to have the
 * same name and the same words, so a safe point cannot exist in one tier's vocabulary alone.
 */
export const SAFE_POINTS = {
  BETWEEN_ATTACHMENT_UPLOADS: {
    where: "before uploading the remaining attachments",
    consequence:
      "the attachments already uploaded stay on the server, the rest stay pending, and nothing was committed",
  },
} as const;

/** The name of a declared safe point. A string that is not one of these will not typecheck at a call site. */
export type SafePointName = keyof typeof SAFE_POINTS;

/** The sentence a frontend shows: *Stopped before uploading the remaining attachments — …* */
export function describeSafePoint(point: SafePointName): string {
  const { where, consequence } = SAFE_POINTS[point];
  return `Stopped ${where} — ${consequence}.`;
}

/**
 * The user stopped an operation at a declared safe point. Not a failure, and callers rank it ahead of one.
 *
 * `name` is `"AbortError"` so that code written against the platform's own cancellation — which branches on the
 * name, because `DOMException` cannot be subclassed usefully — treats this exactly as it treats an aborted
 * `fetch`. Everything this adds over that is on the instance: which safe point, and what is still true.
 */
export class OperationAbandonedError extends Error {
  /** Where it stopped, so a frontend can say more than the message if it has somewhere to say it. */
  readonly safePoint: SafePointName;

  /**
   * Whatever the caller passed to `AbortController.abort(reason)`, if anything.
   *
   * Kept rather than thrown in place of this error: the caller's reason says why they stopped, and this error
   * says what that left behind, which is the half nobody else can supply. Not `Error.cause`, because this package
   * targets ES2020 and that is ES2022.
   */
  readonly abortReason: unknown;

  constructor(safePoint: SafePointName, abortReason?: unknown) {
    super(describeSafePoint(safePoint));
    this.name = "AbortError";
    this.safePoint = safePoint;
    this.abortReason = abortReason;
  }
}

/**
 * Stops here if the signal has been aborted, and says where "here" was.
 *
 * The only way this package consults a signal. Reading `signal.aborted` directly is what
 * `SafePointsAreDeclaredTest` forbids in `src/`, for the reason the Java tier forbids a bare boolean read: a
 * check with no safe point attached to it is a stop wherever the loop happened to be, which is how a half-written
 * state ships behind a responsive control.
 *
 * An already-aborted signal passed in is honoured on the first call — a caller who stopped before this started
 * does not get one more unit of work done first.
 */
export function abandonIfAborted(signal: AbortSignal | undefined, point: SafePointName): void {
  if (signal !== undefined && signal.aborted) {
    throw new OperationAbandonedError(point, signal.reason);
  }
}
