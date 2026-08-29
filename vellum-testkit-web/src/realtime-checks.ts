import { assertEqual, assertTrue, type ContractCheck } from "./contract-checks.js";

/**
 * The behavioural contract for the browser's **realtime** surface — the version-event SSE stream that drives
 * auto-update, and the presence WebSocket behind the "also here" decoration (ADR 0015 phase 3, spec §14.5).
 *
 * <p><b>The axis.</b> Like `ENDPOINT_CONTRACT`, two implementations of one seam: the testkit's in-memory
 * `MemoryRealtimeServer` under vitest, and real `EventSource` / `WebSocket` against a live Vellum server in the e2e
 * tier. The consumers under test — `VersionEventStream` and `PresenceSession` — are the same classes in both.
 *
 * <p><b>Why this surface needed one more than the others did.</b> Every other seam here is request/response: a
 * check calls a verb and reads what comes back. Realtime is neither, and that changes what a fake can hide. The
 * client's own `FakeEventSource` modelled `onopen` / `onmessage` / `onerror` — exactly the three members
 * `VersionEventStream` uses — and every realtime unit test was green against it. It had no `addEventListener`, so no
 * test could express a **named** SSE event, so nothing noticed that the server's `event: revoked` and
 * `event: expired` frames were reaching no one. A double built to match the client cannot report the client is
 * missing something.
 *
 * <p><b>What the checks assume about time.</b> Delivery is asynchronous in both bindings — a microtask in the fake,
 * a network round trip live — so every check waits on a condition with a deadline rather than asserting immediately.
 * {@link RealtimeSubject.settle} lets a binding define what "give it a moment" means; the fake flushes microtasks,
 * the live one sleeps. A check that timed out reports what it was waiting for, because "expected 1, got 0" on an
 * event-driven surface is indistinguishable from a race.
 */

/** The consumer verbs a conformant binding must provide. */
export const REQUIRED_REALTIME_MEMBERS = ["openEvents", "openPresence", "commit", "settle"] as const;

/** A version event as the consumer surfaces it. */
export interface SeenEvent {
  projectId: string;
  branch: string;
  version: string;
}

/** A peer as the presence session surfaces it. */
export interface SeenPeer {
  user: string;
  node: string;
  since: string;
}

/** A running version-event subscription, as a binding hands it back. */
export interface EventsHandle {
  /** Every event delivered so far, in order. */
  seen: SeenEvent[];
  /** Every status transition reported, in order. */
  statuses: string[];
  /**
   * Every terminal notice the server sent — `"revoked"` or `"expired"`. Empty until one arrives.
   *
   * The reason this is its own list rather than an error: the two mean different things to an app, and the server
   * spends a distinct frame on each precisely so a client can tell them apart. Collapsing them into "the stream
   * broke" is the defect this contract was written to catch.
   */
  notices: string[];
  close(): void;
}

/** A running presence subscription. */
export interface PresenceHandle {
  /** The most recent peer snapshot. */
  peers(): SeenPeer[];
  /** Announces a position, as an editor moving between elements does. */
  announce(node: string): void;
  close(): void;
}

/** What a realtime check needs. */
export interface RealtimeSubject {
  /** A project id that does not exist yet; the binding shares it before returning. */
  freshProject(): Promise<string>;
  /** Subscribes to a project's version events. */
  openEvents(projectId: string): Promise<EventsHandle>;
  /** Joins a project's presence room as this binding's own identity. */
  openPresence(projectId: string): Promise<PresenceHandle>;
  /** Joins as a **second, different** user — the peer the "also here" checks look for. */
  openPresenceAsOther(projectId: string): Promise<PresenceHandle>;
  /** Commits to the project, which is what makes a version event happen. Returns the new version. */
  commit(projectId: string): Promise<string>;
  /** Waits long enough for whatever is in flight to arrive. */
  settle(): Promise<void>;
  /**
   * Revokes the subscriber's READ on `projectId`, so the server ends its streams with a `revoked` notice. Optional
   * because it is *binding setup*: the in-memory double models it directly, and the live binding needs an ADMIN to
   * revoke a second user's grant. A binding without it fails the revocation check rather than skipping it — a
   * silent skip would report green for the half of this surface that only exists under revocation.
   */
  revokeRead?(projectId: string): Promise<void>;
}

/**
 * The maximum a check waits for something to arrive before calling it absent.
 *
 * Deliberately under a test runner's default per-test timeout (vitest's is 5s): if the two collide, the runner kills
 * the test first and reports "timed out" instead of the check's own message naming what never arrived — which is the
 * difference between a diagnosis and a shrug. Learnt by hitting it.
 */
const DEADLINE_MS = 2000;

/**
 * Waits until `condition` holds, or fails naming what it was waiting for.
 *
 * Polling rather than a single `settle` because the two bindings are orders of magnitude apart in latency, and a
 * fixed sleep long enough for the live binding would make the fake one needlessly slow — while a sleep tuned to the
 * fake would make the live binding flaky, which on an event-driven surface reads exactly like a real failure.
 */
async function waitFor(subject: RealtimeSubject, what: string, condition: () => boolean): Promise<void> {
  const until = Date.now() + DEADLINE_MS;
  while (Date.now() < until) {
    if (condition()) return;
    await subject.settle();
  }
  assertTrue(condition(), `timed out after ${DEADLINE_MS}ms waiting for ${what}`);
}

/**
 * Whether any peer is announced at `node`.
 *
 * Indexed rather than positional on purpose: no side promises an order for the peer array, and a check reading
 * `peers()[0]` measures that unpromised order as much as the behaviour it is after. Written positionally first,
 * where an appending hub — the fault the very next assertion exists to catch — left the *old* position at index 0
 * and made the check time out looking for the new one instead of failing on the count. Same lesson as the grant map
 * in the gateway contract: an assertion that pins an ordering nobody guarantees fails for the wrong reason.
 */
const at = (presence: PresenceHandle, node: string) => presence.peers().some((peer) => peer.node === node);

export const REALTIME_CONTRACT: ContractCheck[] = [
  {
    name: "implements every realtime verb the contract exercises",
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const missing = REQUIRED_REALTIME_MEMBERS.filter(
        (m) => typeof (s as unknown as Record<string, unknown>)[m] !== "function",
      );
      assertTrue(missing.length === 0, `this binding does not implement ${missing.join(", ")}`);
      assertTrue(typeof s.revokeRead === "function",
        "this binding cannot revoke READ, so it cannot reach the revocation notice — provide revokeRead(), or "
          + "state plainly that this binding is not conformant. Skipping it would report green for the part of "
          + "this surface that only exists when access is taken away.");
    },
  },

  // --- version events (spec §14.5) --------------------------------------------------------------------------------
  {
    name: "a commit produces one version event carrying the version it minted",
    // The whole point of the stream: an app learns that the project moved, and learns *where to*. A stream that
    // delivered an event with a stale or empty version would still light up an "out of date" badge and would send
    // the engine to update to the wrong place.
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const projectId = await s.freshProject();
      const events = await s.openEvents(projectId);
      try {
        const version = await s.commit(projectId);

        await waitFor(s, `a version event on ${projectId}`, () => events.seen.length >= 1);

        assertEqual(events.seen.length, 1, "one commit must produce exactly one event, not zero and not a duplicate");
        assertEqual(events.seen[0]!.projectId, projectId, "the event's projectId");
        assertEqual(events.seen[0]!.version, version, "the event must carry the version the commit returned");
      } finally {
        events.close();
      }
    },
  },
  {
    name: "several commits arrive in order, each with its own version",
    // Anti-vacuity for the check above: a stream that replayed one cached event forever passes it. Ordering matters
    // because an app that applies events in the wrong order can end up believing the project is behind where it is.
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const projectId = await s.freshProject();
      const events = await s.openEvents(projectId);
      try {
        const versions = [await s.commit(projectId), await s.commit(projectId), await s.commit(projectId)];

        await waitFor(s, "three version events", () => events.seen.length >= 3);

        assertEqual(events.seen.length, 3, "three commits, three events");
        assertEqual(events.seen.map((e) => e.version).join(","), versions.join(","),
          "the events must arrive in commit order, each carrying its own version");
      } finally {
        events.close();
      }
    },
  },
  {
    name: "a stream hears only its own project",
    // Isolation, and easy to get wrong in a way nothing else would notice: a hub that fanned every commit to every
    // subscriber would pass every check above, and would make each open project in a multi-project app update
    // whenever any other one was committed to.
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const mine = await s.freshProject();
      const theirs = await s.freshProject();
      const events = await s.openEvents(mine);
      try {
        await s.commit(theirs);
        await s.commit(mine);

        await waitFor(s, `an event on ${mine}`, () => events.seen.length >= 1);
        await s.settle(); // and give the other project's event every chance to arrive wrongly

        assertEqual(events.seen.length, 1, "a subscriber must hear its own project's commit and no other's");
        assertEqual(events.seen[0]!.projectId, mine, "the one event that arrived");
      } finally {
        events.close();
      }
    },
  },
  {
    name: "closing a stream stops delivery",
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const projectId = await s.freshProject();
      const events = await s.openEvents(projectId);
      await s.commit(projectId);
      await waitFor(s, "the first event", () => events.seen.length >= 1);

      events.close();
      await s.commit(projectId);
      await s.settle();

      assertEqual(events.seen.length, 1, "a closed stream must not go on delivering");
    },
  },
  {
    name: "revoking READ ends the stream with a revocation notice, not a silent drop",
    // **The check this contract was written for.** The server spends a distinct named frame on this — `event:
    // revoked` — precisely so a client can stop rather than reconnect: the reconnect re-runs the authorization gate
    // and is denied, so a client that treats revocation as a transient drop burns its whole retry budget hammering a
    // server that already said "stop", and never tells the app why its data went cold.
    //
    // A named SSE event reaches `addEventListener("revoked")` and never `onmessage`. The browser client wired only
    // `onmessage`, so this frame reached nobody, and no unit test could see it because the fake `EventSource` in the
    // client's own suite had no `addEventListener` at all.
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const projectId = await s.freshProject();
      const events = await s.openEvents(projectId);
      try {
        assertTrue(s.revokeRead !== undefined, "this binding cannot revoke READ (see the verbs check)");
        await s.revokeRead!(projectId);
        // Wake the stream. The live server's loop blocks on its event queue and only re-checks authorization when
        // that poll returns — up to its heartbeat interval away — so a revocation with nothing else happening is
        // noticed tens of seconds later. A commit is what an app would do next anyway, and it costs nothing on a
        // binding that pushes the notice immediately.
        await s.commit(projectId);

        await waitFor(s, "a notice that access is gone", () => events.notices.length >= 1);

        // Either name is conformant, and pinning one is pinning a mechanism rather than a behaviour. The server
        // decides between them by *how* it noticed: an active revocation hook sets a flag and sends `revoked`,
        // while a throttled re-authorization that finds the grant gone sends `expired`. Which wins is a race
        // internal to the server, and the live binding lost it — reporting `expired` where this check first
        // demanded `revoked`, for a revocation that had definitely happened.
        //
        // What an app actually depends on is the thing that was broken: it is *told*, by a frame it can act on,
        // instead of watching the connection die and calling it a network blip. Both names carry that, and the
        // client keeps them distinct so an app can still branch (`expired` → re-authenticate, `revoked` → stop).
        assertTrue(events.notices[0] === "revoked" || events.notices[0] === "expired",
          `losing access must end the stream with a notice the app can act on, not as a connection error; `
            + `got ${JSON.stringify(events.notices[0])}`);
      } finally {
        events.close();
      }
    },
  },

  // --- presence (the "also here" channel) --------------------------------------------------------------------------
  {
    name: "another user's announcement shows up as a peer",
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const projectId = await s.freshProject();
      const mine = await s.openPresence(projectId);
      const theirs = await s.openPresenceAsOther(projectId);
      try {
        theirs.announce("book");

        await waitFor(s, "the other user to appear as a peer", () => mine.peers().length >= 1);

        assertEqual(mine.peers().length, 1, "exactly the one other participant");
        assertEqual(mine.peers()[0]!.node, "book", "the peer must carry the node it announced");
      } finally {
        mine.close();
        theirs.close();
      }
    },
  },
  {
    name: "the snapshot is self-inclusive, and names who announced",
    // Written the other way round first — asserting that a lone participant sees *no* peers, on the reasoning that
    // a hub showing you yourself is obviously wrong — and the live binding refused it on the first run. The server's
    // snapshot **includes** the announcing user, and self-exclusion is the app's job: the example SPA filters the
    // local user before rendering "also here", and the RCP passes its own `me()` down for the same purpose.
    //
    // So the property worth pinning is not "you are absent" but "every entry says who it is", because an app can
    // only filter itself out of a list that names its members. The in-memory double had to be corrected to match.
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const projectId = await s.freshProject();
      const mine = await s.openPresence(projectId);
      try {
        mine.announce("book");

        await waitFor(s, "your own announcement to come back in the snapshot", () => at(mine, "book"));

        assertEqual(mine.peers().length, 1, "a lone participant sees exactly itself, and no one else");
        assertTrue(typeof mine.peers()[0]!.user === "string" && mine.peers()[0]!.user.length > 0,
          "every entry must name its user — an app cannot filter itself out of a list that does not say who is in it");
      } finally {
        mine.close();
      }
    },
  },
  {
    name: "a peer that leaves disappears from the snapshot",
    // Without this, "also here" accumulates ghosts — the state an app cannot distinguish from a colleague who is
    // still there, and the reason presence is a live snapshot rather than a log.
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const projectId = await s.freshProject();
      const mine = await s.openPresence(projectId);
      const theirs = await s.openPresenceAsOther(projectId);
      try {
        theirs.announce("book");
        await waitFor(s, "the peer to appear", () => mine.peers().length >= 1);

        theirs.close();

        await waitFor(s, "the peer to disappear", () => mine.peers().length === 0);
      } finally {
        mine.close();
        theirs.close();
      }
    },
  },
  {
    name: "moving between elements replaces the peer's position rather than adding one",
    // An editor announces on every selection change, so this is the common case rather than an edge one: a hub that
    // appended would show one colleague as a dozen, each at a stale node.
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const projectId = await s.freshProject();
      const mine = await s.openPresence(projectId);
      const theirs = await s.openPresenceAsOther(projectId);
      try {
        theirs.announce("book");
        await waitFor(s, "the first position", () => at(mine, "book"));

        theirs.announce("author");

        await waitFor(s, "the moved position", () => at(mine, "author"));
        assertEqual(mine.peers().length, 1, "moving must replace the announcement, not add a second");
        assertTrue(!at(mine, "book"), "the position the peer left must be gone, not kept alongside the new one");
      } finally {
        mine.close();
        theirs.close();
      }
    },
  },
  {
    name: "presence rooms are per project",
    // The same isolation the event stream needs, and the same failure: one shared room would show an app's users
    // every colleague on the server, on projects they may not even be able to read.
    async run(subject) {
      const s = subject as unknown as RealtimeSubject;
      const mineProject = await s.freshProject();
      const otherProject = await s.freshProject();
      const mine = await s.openPresence(mineProject);
      const elsewhere = await s.openPresenceAsOther(otherProject);
      try {
        elsewhere.announce("book");
        await s.settle();

        assertEqual(mine.peers().length, 0, "a participant in another project's room must not appear here");
      } finally {
        mine.close();
        elsewhere.close();
      }
    },
  },
];
