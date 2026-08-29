/**
 * Fake realtime channels for the client's own tests — **compiler-checked against the platform interfaces**.
 *
 * <p><b>Why these are declared `implements EventSource` / `implements WebSocket`.</b> The fakes these replace were
 * hand-rolled per test file and modelled exactly the members `VersionEventStream` and `PresenceSession` happened to
 * call: `onopen`, `onmessage`, `onerror`. Each was handed to the client through `as unknown as EventSource`, a cast
 * that erases every check the compiler could have made — and what it erased was the one that mattered. Neither fake
 * had `addEventListener`, so no test could express a **named** SSE event, so nothing noticed that the server's
 * `event: revoked` and `event: expired` frames were reaching nobody at all. The client had never registered for
 * them, and no double could have said so.
 *
 * <p>TypeScript's DOM library is the specification, written outside this repository, so `implements` makes it the
 * judge of whether a double is a complete stand-in — including for members nobody here thought of. That is the
 * whole difference between a fake built from the protocol and one built from the client.
 *
 * <p><b>Why they extend `EventTarget`.</b> The dispatch is then the platform's own rather than an imitation of it
 * written here. For a defect that *is* a dispatch-semantics defect — a named event reaches `addEventListener` and
 * never `onmessage` — a hand-written listener map would put the thing under test and the thing testing it in the
 * same hands.
 *
 * <p>The `readonly instances` registries are the one concession to test convenience: several tests count how many
 * connections a reconnect made, which is otherwise unobservable from outside.
 */

/** A fake `EventSource`. Drive it with {@link open}, {@link emit}, {@link emitNamed}, {@link fail}. */
export class FakeEventSource extends EventTarget implements EventSource {
  static instances: FakeEventSource[] = [];
  static reset(): void {
    FakeEventSource.instances = [];
  }

  readonly CONNECTING = 0 as const;
  readonly OPEN = 1 as const;
  readonly CLOSED = 2 as const;
  readonly withCredentials = false;
  readyState: number = 0;
  closed = false;

  onopen: ((this: EventSource, ev: Event) => unknown) | null = null;
  onmessage: ((this: EventSource, ev: MessageEvent) => unknown) | null = null;
  onerror: ((this: EventSource, ev: Event) => unknown) | null = null;

  constructor(readonly url: string) {
    super();
    FakeEventSource.instances.push(this);
  }

  // `EventSource` narrows these past what `EventTarget` declares, so a subclass has to restate them even though the
  // inherited behaviour is exactly what is wanted. They delegate straight through.
  override addEventListener<K extends keyof EventSourceEventMap>(type: K,
    listener: (this: EventSource, ev: EventSourceEventMap[K]) => unknown,
    options?: boolean | AddEventListenerOptions): void;
  override addEventListener(type: string, listener: (this: EventSource, event: MessageEvent) => unknown,
    options?: boolean | AddEventListenerOptions): void;
  override addEventListener(type: string, listener: EventListenerOrEventListenerObject,
    options?: boolean | AddEventListenerOptions): void;
  override addEventListener(type: string, listener: unknown, options?: boolean | AddEventListenerOptions): void {
    super.addEventListener(type, listener as EventListenerOrEventListenerObject, options);
  }

  override removeEventListener<K extends keyof EventSourceEventMap>(type: K,
    listener: (this: EventSource, ev: EventSourceEventMap[K]) => unknown,
    options?: boolean | EventListenerOptions): void;
  override removeEventListener(type: string, listener: (this: EventSource, event: MessageEvent) => unknown,
    options?: boolean | EventListenerOptions): void;
  override removeEventListener(type: string, listener: EventListenerOrEventListenerObject,
    options?: boolean | EventListenerOptions): void;
  override removeEventListener(type: string, listener: unknown, options?: boolean | EventListenerOptions): void {
    super.removeEventListener(type, listener as EventListenerOrEventListenerObject, options);
  }

  close(): void {
    this.closed = true;
    this.readyState = this.CLOSED;
  }

  /** The connection completing. */
  open(): void {
    this.readyState = this.OPEN;
    const event = new Event("open");
    this.onopen?.call(this as EventSource, event);
    this.dispatchEvent(event);
  }

  /** An unnamed `data:` frame — what `onmessage` receives. */
  emit(data: string): void {
    const event = new MessageEvent("message", { data });
    this.onmessage?.call(this as EventSource, event);
    this.dispatchEvent(event);
  }

  /** A **named** frame. Reaches only listeners registered for that name, because `EventTarget` says so. */
  emitNamed(type: string, data: string): void {
    this.dispatchEvent(new MessageEvent(type, { data }));
  }

  fail(): void {
    const event = new Event("error");
    this.onerror?.call(this as EventSource, event);
    this.dispatchEvent(event);
  }
}

/** A fake `WebSocket`. Drive it with {@link open}, {@link emit}, {@link fail}. */
export class FakeWebSocket extends EventTarget implements WebSocket {
  static instances: FakeWebSocket[] = [];
  static reset(): void {
    FakeWebSocket.instances = [];
  }

  readonly CONNECTING = 0 as const;
  readonly OPEN = 1 as const;
  readonly CLOSING = 2 as const;
  readonly CLOSED = 3 as const;
  readonly extensions = "";
  readonly protocol = "";
  readonly bufferedAmount = 0;
  binaryType: BinaryType = "blob";
  readyState = 0;
  closed = false;
  readonly sent: string[] = [];

  onopen: ((this: WebSocket, ev: Event) => unknown) | null = null;
  onmessage: ((this: WebSocket, ev: MessageEvent) => unknown) | null = null;
  onerror: ((this: WebSocket, ev: Event) => unknown) | null = null;
  onclose: ((this: WebSocket, ev: CloseEvent) => unknown) | null = null;

  constructor(readonly url: string) {
    super();
    FakeWebSocket.instances.push(this);
  }

  override addEventListener<K extends keyof WebSocketEventMap>(type: K,
    listener: (this: WebSocket, ev: WebSocketEventMap[K]) => unknown,
    options?: boolean | AddEventListenerOptions): void;
  override addEventListener(type: string, listener: EventListenerOrEventListenerObject,
    options?: boolean | AddEventListenerOptions): void;
  override addEventListener(type: string, listener: unknown, options?: boolean | AddEventListenerOptions): void {
    super.addEventListener(type, listener as EventListenerOrEventListenerObject, options);
  }

  override removeEventListener<K extends keyof WebSocketEventMap>(type: K,
    listener: (this: WebSocket, ev: WebSocketEventMap[K]) => unknown,
    options?: boolean | EventListenerOptions): void;
  override removeEventListener(type: string, listener: EventListenerOrEventListenerObject,
    options?: boolean | EventListenerOptions): void;
  override removeEventListener(type: string, listener: unknown, options?: boolean | EventListenerOptions): void {
    super.removeEventListener(type, listener as EventListenerOrEventListenerObject, options);
  }

  send(data: string | ArrayBufferLike | Blob | ArrayBufferView): void {
    if (typeof data === "string") this.sent.push(data);
  }

  /**
   * Idempotent, as the platform's is: a second `close()` on a closed socket does nothing and fires nothing.
   *
   * The fake this replaces only set two flags and dispatched no `close` event at all, so the question never came
   * up. Once it fires one, a consumer whose close handler tidies up by closing the socket re-enters here — and the
   * first version of this method recursed until the stack ran out.
   */
  close(code?: number, reason?: string): void {
    if (this.readyState === this.CLOSED) return;
    this.closed = true;
    this.readyState = this.CLOSED;
    const event = closeEvent(code ?? 1000, reason ?? "");
    this.onclose?.call(this as WebSocket, event);
    this.dispatchEvent(event);
  }

  open(): void {
    this.readyState = this.OPEN;
    const event = new Event("open");
    this.onopen?.call(this as WebSocket, event);
    this.dispatchEvent(event);
  }

  emit(data: string): void {
    const event = new MessageEvent("message", { data });
    this.onmessage?.call(this as WebSocket, event);
    this.dispatchEvent(event);
  }

  fail(): void {
    const event = new Event("error");
    this.onerror?.call(this as WebSocket, event);
    this.dispatchEvent(event);
  }
}

/**
 * A `close` event carrying its code and reason.
 *
 * `CloseEvent` is a browser global and is not one in every Node runtime these tests run under, while `Event` and
 * `MessageEvent` are — so the constructor is used where it exists and an `Event` carrying the same fields stands in
 * where it does not.
 */
function closeEvent(code: number, reason: string): CloseEvent {
  const Ctor = (globalThis as { CloseEvent?: new (type: string, init: { code: number; reason: string }) => CloseEvent })
    .CloseEvent;
  if (Ctor) return new Ctor("close", { code, reason });
  return Object.assign(new Event("close"), { code, reason, wasClean: code === 1000 }) as unknown as CloseEvent;
}
