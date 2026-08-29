/**
 * An in-memory stand-in for the two **realtime channels** — the version-event SSE stream and the presence WebSocket —
 * that `VersionEventStream` and `PresenceSession` consume (ADR 0015 phase 3).
 *
 * <p><b>Why this exists, and what its predecessor got wrong.</b> The client's own unit tests already had a
 * `FakeEventSource`. It modelled `onopen` / `onmessage` / `onerror` and nothing else — precisely the members
 * `VersionEventStream` happened to use. A double shaped to what the client already does cannot report that the
 * client does not do enough, and it did not: the server sends `event: revoked` and `event: expired` as **named** SSE
 * events, which reach a listener registered with `addEventListener` and never reach `onmessage`, and the browser
 * client wired only `onmessage`. Both frames were silently dropped for as long as they have existed.
 *
 * <p>So this double implements the parts of the platform contract the client does *not* currently use:
 * `addEventListener` with correct named-event dispatch, `readyState`, close codes. A fake that models only the happy
 * path is a fixture that agrees with whoever wrote it.
 *
 * <p><b>What it is not.</b> It is not a transport: nothing here parses `text/event-stream` bytes or speaks the
 * WebSocket framing protocol, and it cannot tell you that the server's wire format is what the client expects. That
 * is the live binding's job. What this pins is the *behaviour a consumer depends on* — an event reaches the right
 * subscriber, a peer list excludes you, a revocation is definitive — so that both bindings are held to one story.
 */

/** A version event as the SSE `data:` frame carries it (spec §14.5). */
export interface MemoryVersionEvent {
  projectId: string;
  branch: string;
  version: string;
}

/** One peer in a `present` snapshot, as the presence codec spells it. */
export interface MemoryPeer {
  user: string;
  node: string;
  since: string;
}

/**
 * A fake `EventSource` — declared `implements EventSource`, and built on the **real** `EventTarget`.
 *
 * <p>Both halves of that are deliberate, and both are the direct consequence of what this double was written to
 * catch.
 *
 * <p><b>`implements EventSource`</b> makes the compiler the judge of whether this fake is a complete stand-in.
 * TypeScript's DOM library is the specification, written by someone outside this repository, so it can require a
 * member nobody here thought of — which is exactly the failure that hid the named-frame defect. A double reached
 * through `as unknown as EventSource` is checked against nothing at all.
 *
 * <p><b>Extending `EventTarget`</b> means the platform routes named events rather than an imitation of it written
 * here. Since the whole finding is about named-event dispatch semantics — `event: revoked` reaches
 * `addEventListener("revoked")` and never `onmessage` — a hand-rolled listener map would have put the thing under
 * test and the thing testing it in the same hands.
 */
class MemorySource extends EventTarget implements EventSource {
  readonly CONNECTING = 0 as const;
  readonly OPEN = 1 as const;
  readonly CLOSED = 2 as const;
  readonly withCredentials = false;
  readyState: number = 0;
  closed = false;

  /** The `on*` properties. Kept as plain fields, and dispatched to alongside listeners, as a browser does. */
  onopen: ((this: EventSource, ev: Event) => unknown) | null = null;
  onmessage: ((this: EventSource, ev: MessageEvent) => unknown) | null = null;
  onerror: ((this: EventSource, ev: Event) => unknown) | null = null;

  constructor(
    readonly url: string,
    readonly projectId: string,
    private readonly onClose: (source: MemorySource) => void,
  ) {
    super();
  }

  /**
   * `EventSource` narrows these beyond what `EventTarget` declares — its listener parameter is a `MessageEvent`,
   * not an `Event` — so a subclass has to restate them even though the inherited behaviour is exactly right. They
   * delegate straight to `EventTarget`, which is the point: the dispatch is the platform's.
   */
  addEventListener<K extends keyof EventSourceEventMap>(type: K,
    listener: (this: EventSource, ev: EventSourceEventMap[K]) => unknown,
    options?: boolean | AddEventListenerOptions): void;
  addEventListener(type: string, listener: (this: EventSource, event: MessageEvent) => unknown,
    options?: boolean | AddEventListenerOptions): void;
  addEventListener(type: string, listener: EventListenerOrEventListenerObject,
    options?: boolean | AddEventListenerOptions): void;
  addEventListener(type: string, listener: unknown, options?: boolean | AddEventListenerOptions): void {
    super.addEventListener(type, listener as EventListenerOrEventListenerObject, options);
  }

  removeEventListener<K extends keyof EventSourceEventMap>(type: K,
    listener: (this: EventSource, ev: EventSourceEventMap[K]) => unknown,
    options?: boolean | EventListenerOptions): void;
  removeEventListener(type: string, listener: (this: EventSource, event: MessageEvent) => unknown,
    options?: boolean | EventListenerOptions): void;
  removeEventListener(type: string, listener: EventListenerOrEventListenerObject,
    options?: boolean | EventListenerOptions): void;
  removeEventListener(type: string, listener: unknown, options?: boolean | EventListenerOptions): void {
    super.removeEventListener(type, listener as EventListenerOrEventListenerObject, options);
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    this.readyState = this.CLOSED;
    this.onClose(this);
  }

  /** Delivers an unnamed `data:` frame — `onmessage`, plus anything listening for `"message"`. */
  deliverMessage(data: string): void {
    if (this.closed) return;
    const event = new MessageEvent("message", { data });
    this.onmessage?.call(this as EventSource, event);
    this.dispatchEvent(event);
  }

  /**
   * Delivers a **named** frame. Reaches only listeners registered for that name — never `onmessage` — because that
   * is what `EventTarget` does, not because this class decided to.
   */
  deliverNamed(type: string, data: string): void {
    if (this.closed) return;
    this.dispatchEvent(new MessageEvent(type, { data }));
  }

  fail(): void {
    if (this.closed) return;
    const event = new Event("error");
    this.onerror?.call(this as EventSource, event);
    this.dispatchEvent(event);
  }

  opened(): void {
    this.readyState = this.OPEN;
    const event = new Event("open");
    this.onopen?.call(this as EventSource, event);
    this.dispatchEvent(event);
  }
}

const OPEN = 1;
const CLOSED = 3;

/**
 * A fake `WebSocket` carrying the presence frames — declared `implements WebSocket` and built on the real
 * `EventTarget`, for the same reason {@link MemorySource} is. See that class for the argument.
 */
class MemorySocket extends EventTarget implements WebSocket {
  readonly CONNECTING = 0 as const;
  readonly OPEN = 1 as const;
  readonly CLOSING = 2 as const;
  readonly CLOSED = 3 as const;
  readonly extensions = "";
  readonly protocol = "";
  readonly bufferedAmount = 0;
  binaryType: BinaryType = "blob";
  readyState = 0;

  onopen: ((this: WebSocket, ev: Event) => unknown) | null = null;
  onmessage: ((this: WebSocket, ev: MessageEvent) => unknown) | null = null;
  onerror: ((this: WebSocket, ev: Event) => unknown) | null = null;
  onclose: ((this: WebSocket, ev: CloseEvent) => unknown) | null = null;
  readonly sent: string[] = [];

  constructor(
    readonly url: string,
    readonly projectId: string,
    readonly user: string,
    private readonly onSend: (socket: MemorySocket, frame: string) => void,
    private readonly onClosed: (socket: MemorySocket) => void,
  ) {
    super();
  }

  /** As with {@link MemorySource}, `WebSocket` narrows these past `EventTarget`, so they are restated verbatim. */
  addEventListener<K extends keyof WebSocketEventMap>(type: K,
    listener: (this: WebSocket, ev: WebSocketEventMap[K]) => unknown,
    options?: boolean | AddEventListenerOptions): void;
  addEventListener(type: string, listener: EventListenerOrEventListenerObject,
    options?: boolean | AddEventListenerOptions): void;
  addEventListener(type: string, listener: unknown, options?: boolean | AddEventListenerOptions): void {
    super.addEventListener(type, listener as EventListenerOrEventListenerObject, options);
  }

  removeEventListener<K extends keyof WebSocketEventMap>(type: K,
    listener: (this: WebSocket, ev: WebSocketEventMap[K]) => unknown,
    options?: boolean | EventListenerOptions): void;
  removeEventListener(type: string, listener: EventListenerOrEventListenerObject,
    options?: boolean | EventListenerOptions): void;
  removeEventListener(type: string, listener: unknown, options?: boolean | EventListenerOptions): void {
    super.removeEventListener(type, listener as EventListenerOrEventListenerObject, options);
  }

  send(frame: string | ArrayBufferLike | Blob | ArrayBufferView): void {
    // The platform throws when a socket is not open. The presence session models a send-while-disconnected as a
    // dropped advisory frame instead, and this double follows the client's model rather than the platform's — a
    // difference worth naming, since it is the one place this fake is deliberately more forgiving.
    if (this.readyState !== OPEN || typeof frame !== "string") return;
    this.sent.push(frame);
    this.onSend(this, frame);
  }

  close(code?: number, reason?: string): void {
    this.hangUp(code ?? 1000, reason ?? "");
  }

  opened(): void {
    this.readyState = OPEN;
    const event = new Event("open");
    this.onopen?.call(this as WebSocket, event);
    this.dispatchEvent(event);
  }

  deliver(frame: string): void {
    if (this.readyState !== OPEN) return;
    const event = new MessageEvent("message", { data: frame });
    this.onmessage?.call(this as WebSocket, event);
    this.dispatchEvent(event);
  }

  /** The server hanging up on this socket — a drop the client should treat as transient. */
  drop(code = 1006): void {
    this.hangUp(code, "");
  }

  private hangUp(code: number, reason: string): void {
    if (this.readyState === CLOSED) return;
    this.readyState = CLOSED;
    this.onClosed(this);
    const event = closeEvent(code, reason);
    this.onclose?.call(this as WebSocket, event);
    this.dispatchEvent(event);
  }
}

/**
 * The double itself: a version-event bus and a presence hub, both keyed by project.
 *
 * Point a `Realtime` at it with {@link factoriesFor}, which returns the `eventSourceFactory` / `webSocketFactory`
 * pair bound to one username — presence needs an identity, and a second participant is a second call.
 */
export class MemoryRealtimeServer {
  private readonly streams = new Map<string, Set<MemorySource>>();
  private readonly rooms = new Map<string, Set<MemorySocket>>();
  private readonly announced = new Map<MemorySocket, { node: string; since: string }>();
  /** Projects whose READ has been revoked — a stream opened afterwards is refused, as the live server refuses it. */
  private readonly revoked = new Set<string>();
  private opens = 0;

  /** The factory pair a {@link Realtime} is constructed with, bound to `user`. */
  factoriesFor(user: string): {
    eventSourceFactory: (url: string) => EventSource;
    webSocketFactory: (url: string) => WebSocket;
  } {
    return {
      // No `as unknown as` here: `MemorySource implements EventSource`, so the compiler checks that this double is
      // a complete stand-in every time it is built. That check is the guard the named-frame defect got past — a
      // double reached through a double cast is compared to nothing at all.
      eventSourceFactory: (url) => this.openStream(url),
      webSocketFactory: (url) => this.openSocket(url, user),
    };
  }

  /** How many event streams have ever been opened — the count a reconnect check reads. */
  streamOpenCount(): number {
    return this.opens;
  }

  /** How many event streams are open on `projectId` right now. */
  openStreams(projectId: string): number {
    return this.streams.get(projectId)?.size ?? 0;
  }

  /** Publishes a version event to every stream subscribed to that project — and to no other. */
  publishVersion(event: MemoryVersionEvent): void {
    const frame = JSON.stringify(event);
    for (const source of [...(this.streams.get(event.projectId) ?? [])]) source.deliverMessage(frame);
  }

  /**
   * READ was revoked on `projectId` while streams were open. The live server writes a **named** `revoked` frame and
   * then ends the stream: a definitive close, so a client stops rather than treating it as a transient drop, and a
   * reconnect is denied because the authorization gate re-runs.
   */
  revokeRead(projectId: string): void {
    this.revoked.add(projectId);
    for (const source of [...(this.streams.get(projectId) ?? [])]) {
      source.deliverNamed("revoked", JSON.stringify({ reason: "read access revoked" }));
      source.fail(); // the stream ends after the frame, as the server's `return` does
    }
  }

  /**
   * The session behind these streams is no longer valid. Distinguished from revocation because the client's correct
   * response differs: re-authenticate and resubscribe, rather than stop.
   */
  expireSession(projectId: string): void {
    for (const source of [...(this.streams.get(projectId) ?? [])]) {
      source.deliverNamed("expired", JSON.stringify({ reason: "session no longer valid" }));
      source.fail();
    }
  }

  /** A plain network drop — no frame, just a dead connection. The client should reconnect. */
  dropStreams(projectId: string): void {
    for (const source of [...(this.streams.get(projectId) ?? [])]) source.fail();
  }

  /** Drops every presence socket on a project, as a server restart or a proxy timeout would. */
  dropPresence(projectId: string): void {
    for (const socket of [...(this.rooms.get(projectId) ?? [])]) socket.drop();
  }

  /** The peers currently announced on `projectId`, as the hub sees them. */
  peersOn(projectId: string): MemoryPeer[] {
    return this.peerList(projectId);
  }

  private openStream(url: string): MemorySource {
    const projectId = projectFrom(url, "projects");
    const source = new MemorySource(url, projectId, (s) => this.streams.get(s.projectId)?.delete(s));
    this.opens += 1;
    if (this.revoked.has(projectId)) {
      // Opening after a revocation fails, the way the live server's re-run authorization check fails it. Deferred so
      // the caller has wired its handlers first — a synchronous failure inside the factory is not what a socket does.
      later(() => source.fail());
      return source;
    }
    let held = this.streams.get(projectId);
    if (!held) this.streams.set(projectId, (held = new Set()));
    held.add(source);
    later(() => source.opened());
    return source;
  }

  private openSocket(url: string, user: string): MemorySocket {
    const projectId = projectFrom(url, "presence");
    const socket = new MemorySocket(
      url, projectId, user,
      (s, frame) => this.receive(s, frame),
      (s) => {
        this.rooms.get(s.projectId)?.delete(s);
        this.announced.delete(s);
        this.broadcast(s.projectId);
      },
    );
    let room = this.rooms.get(projectId);
    if (!room) this.rooms.set(projectId, (room = new Set()));
    room.add(socket);
    later(() => {
      socket.opened();
      this.broadcast(projectId); // a joiner is told who is already here, before it announces anything
    });
    return socket;
  }

  private receive(socket: MemorySocket, frame: string): void {
    let parsed: { t?: string; node?: string; since?: string };
    try {
      parsed = JSON.parse(frame) as { t?: string; node?: string; since?: string };
    } catch {
      return; // the hub ignores an unparseable frame rather than dropping the socket
    }
    if (parsed.t === "announce" && typeof parsed.node === "string") {
      this.announced.set(socket, { node: parsed.node, since: parsed.since ?? new Date(0).toISOString() });
      this.broadcast(socket.projectId);
    } else if (parsed.t === "withdraw") {
      this.announced.delete(socket);
      this.broadcast(socket.projectId);
    } else if (parsed.t === "ping") {
      socket.deliver(JSON.stringify({ t: "pong" }));
    }
  }

  /**
   * Sends every socket in the room the `present` snapshot.
   *
   * <p><b>The snapshot is self-inclusive</b> — an announcing user appears in their own list — because that is what
   * the live server does, and self-exclusion is the *app's* job: the example SPA filters the local user out before
   * rendering "also here", and the RCP's `PresenceService` passes `me()` down for the same purpose.
   *
   * <p>This double excluded the caller at first, on the reasoning that a hub which showed you yourself would be
   * obviously wrong. The contract's live binding disagreed with it immediately — which is the entire point of
   * binding a contract twice, and a reminder that "obviously the server would do X" is a hypothesis about someone
   * else's code.
   */
  private broadcast(projectId: string): void {
    const peers = this.peerList(projectId);
    for (const socket of this.rooms.get(projectId) ?? []) {
      socket.deliver(JSON.stringify({ t: "present", peers }));
    }
  }

  private peerList(projectId: string): MemoryPeer[] {
    const peers: MemoryPeer[] = [];
    for (const socket of this.rooms.get(projectId) ?? []) {
      const held = this.announced.get(socket);
      if (held) peers.push({ user: socket.user, node: held.node, since: held.since });
    }
    return peers;
  }
}

/**
 * A `close` event carrying its code and reason.
 *
 * `CloseEvent` is a browser global and is *not* one in every Node runtime this testkit runs under, while `Event` and
 * `MessageEvent` are — so the constructor is used where it exists and an `Event` carrying the same two fields
 * stands in where it does not. The consumer reads `code` and `reason` and nothing else, so the substitute is
 * indistinguishable to it; naming the difference here is cheaper than a fake that only works in one host.
 */
function closeEvent(code: number, reason: string): CloseEvent {
  const Ctor = (globalThis as { CloseEvent?: new (type: string, init: { code: number; reason: string }) => CloseEvent })
    .CloseEvent;
  if (Ctor) return new Ctor("close", { code, reason });
  return Object.assign(new Event("close"), { code, reason, wasClean: code === 1000 }) as unknown as CloseEvent;
}

/**
 * Defers to a later **macrotask**, which is how long a real connection takes to open.
 *
 * The distinction is load-bearing and cost a debugging round to find. `Realtime.openVersionEvents` awaits a ticket
 * mint before it returns the source, and the consumer attaches `onopen` / `onmessage` only after that promise
 * resolves. A double that announced the connection on a *microtask* would fire `opened()` while those handlers were
 * still null — so the stream never reported open, never delivered, and every check timed out. A real `EventSource`
 * cannot be that eager; a fake that is, is not modelling the platform, it is modelling nothing.
 */
const later = (run: () => void) => setTimeout(run, 0);

/** Pulls the project id out of `…/{segment}/{projectId}…` or `…/projects/{projectId}/events`. */
function projectFrom(url: string, segment: string): string {
  const path = url.split("?")[0] ?? "";
  const parts = path.split("/").filter((p) => p.length > 0);
  const at = parts.lastIndexOf(segment);
  const found = at >= 0 ? parts[at + 1] : undefined;
  return found === undefined ? "" : decodeURIComponent(found);
}
