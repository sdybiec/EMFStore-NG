import { AclGateway, PresenceSession, Realtime, RepositoryEndpoint, VellumTransport, VersionEventStream }
  from "../dist/index.js";
import type { Peer, VersionEvent } from "../dist/index.js";
import { REALTIME_CONTRACT } from "../../vellum-testkit-web/dist/index.js";

/**
 * The live binding of the realtime conformance contract: the production `VersionEventStream` and `PresenceSession`
 * over the browser's **real** `EventSource` and `WebSocket`, against a real Vellum server.
 *
 * The other binding runs the same consumers over the testkit's `MemoryRealtimeServer`. What the pair pins is that an
 * app's realtime behaviour is the same on both — and this side is the only one that can prove the wire format is
 * what the consumers expect, because it is the only one that goes through `text/event-stream` bytes and real
 * WebSocket framing.
 *
 * Two users, as the presence checks require: `e2e` is the subscriber and the projects' ADMIN, `ada` is the second
 * participant. `ada` needs READ on each project to join its presence room or open its event stream, which is also
 * what makes the revocation check reachable — revoking that grant is what ends `ada`'s stream.
 */
const BASE = {
  elements: [
    {
      id: "book",
      type: "Book",
      attributes: { title: { k: "s", v: "orig" }, pages: { k: "i", v: 100 } },
      references: {},
      maps: {},
      featureMaps: {},
      multiAttributes: {},
    },
  ],
};

const log = (message: string) => ({ author: "e2e", timestamp: null, message });
const edit = (to: string) => ({
  op: "attribute", element: "book", feature: "title",
  oldValue: { k: "s", v: "orig" }, newValue: { k: "s", v: to },
});

async function sessionFor(origin: string, username: string, password: string): Promise<VellumTransport> {
  const login = await fetch(origin + "/login", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ username, password }),
  });
  if (!login.ok) throw new Error(`login as ${username} failed: HTTP ${login.status}`);
  const { sessionId } = await login.json();
  const transport = new VellumTransport({ baseUrl: origin });
  transport.setSession(sessionId);
  return transport;
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

/** Waits for a channel to report itself open, so a handle is never handed back before it is subscribed. */
async function awaitOpen(ready: () => boolean, what: string): Promise<void> {
  for (let i = 0; i < 200; i++) {
    if (ready()) return;
    await sleep(25);
  }
  throw new Error(`${what} never reported open`);
}

(window as unknown as { runRealtimeContract: (o: string) => Promise<unknown> }).runRealtimeContract = async (
  origin: string,
) => {
  const mine = await sessionFor(origin, "e2e", "e2epass");
  const theirs = await sessionFor(origin, "ada", "adapass");
  const endpoint = new RepositoryEndpoint(mine);
  const acl = new AclGateway(mine);
  // The subscriber in every check is `ada`, not the project's owner. That is what makes revocation reachable: the
  // owner's ADMIN cannot be revoked (the last-admin invariant refuses it), so a contract that subscribed as the
  // owner could never reach the one behaviour that only exists when access is taken away.
  const subscriber = new Realtime(theirs);
  const secondParty = new Realtime(mine);

  let n = 0;
  const results: Array<{ name: string; ok: boolean; ms?: number; error?: string }> = [];

  const joinPresence = async (realtime: Realtime, projectId: string) => {
    let latest: Peer[] = [];
    const statuses: string[] = [];
    const failures: string[] = [];
    const session = PresenceSession.open(realtime, projectId, {
      onPeers: (peers: Peer[]) => (latest = peers),
      onStatus: (status: string) => statuses.push(status),
      onError: (e: unknown) => failures.push(e instanceof Error ? `${e.name}: ${e.message}` : String(e)),
    });
    await awaitOpen(
      () => statuses.includes("open"),
      `a presence session on ${projectId} (statuses: ${statuses.join(">") || "none"}; errors: ${failures.join("; ") || "none"})`,
    );
    return {
      peers: () => latest,
      announce: (node: string) => session.announce(node),
      close: () => session.close(),
    };
  };

  const subject = {
    async freshProject(): Promise<string> {
      const projectId = `realtime-contract-${Date.now()}-${n++}`;
      await endpoint.share(projectId, BASE, log("init"));
      await acl.grant(projectId, "ada", "READER"); // the subscriber must be able to read before it can subscribe
      return projectId;
    },

    async openEvents(projectId: string) {
      const handle = {
        seen: [] as VersionEvent[],
        statuses: [] as string[],
        notices: [] as string[],
        close: () => stream.close(),
      };
      const stream = VersionEventStream.open(subscriber, projectId, {
        onEvent: (event: VersionEvent) => handle.seen.push(event),
        onStatus: (status: string) => handle.statuses.push(status),
        onNotice: (notice: string) => handle.notices.push(notice),
        // One quick retry, not the production schedule: a check that ends a stream deliberately should not have to
        // wait out an exponential backoff to observe it.
        backoff: { baseMillis: 20, maxMillis: 50, maxAttempts: 2 },
      });
      await awaitOpen(() => handle.statuses.includes("open"), `an event stream on ${projectId}`);
      return handle;
    },

    openPresence: (projectId: string) => joinPresence(subscriber, projectId),
    openPresenceAsOther: (projectId: string) => joinPresence(secondParty, projectId),

    async commit(projectId: string): Promise<string> {
      const base = await endpoint.headOf(projectId, "trunk");
      const message = `edit-${n++}`;
      const receipt = await endpoint.commit(
        projectId, "trunk", base,
        { operations: [edit(message)], logMessage: log(message) }, log(message),
      );
      return receipt.version;
    },

    async revokeRead(projectId: string): Promise<void> {
      await acl.revoke(projectId, "ada");
    },

    /** A real network turn. Short, because `waitFor` polls: this is a granularity, not a total budget. */
    settle: () => sleep(50),
  };

  for (const check of REALTIME_CONTRACT) {
    const started = Date.now();
    try {
      await check.run(subject as never);
      results.push({ name: check.name, ok: true, ms: Date.now() - started });
    } catch (e) {
      results.push({
        name: check.name, ok: false, ms: Date.now() - started,
        error: e instanceof Error ? e.message : String(e),
      });
    }
  }
  return { expected: REALTIME_CONTRACT.length, results };
};
