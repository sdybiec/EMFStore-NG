import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { Realtime } from "../src/realtime.js";
import { VellumTransport } from "../src/transport.js";
import { AutoUpdater, startAutoUpdate, workspaceClientTarget } from "../src/realtime/auto-update.js";
import type { AutoUpdateTarget } from "../src/realtime/auto-update.js";
import type { UpdateOutcome } from "../src/runtime/workspace-host.js";
import type { VersionEvent } from "../src/realtime/events.js";
import { DEFAULT_BRANCH } from "../src/branches.js";
import { mockFetch } from "./support.js";

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));
const ev = (over: Partial<VersionEvent> = {}): VersionEvent => ({
  projectId: "proj",
  branch: DEFAULT_BRANCH,
  version: "v1",
  ...over,
});

/**
 * A controllable update target: each `update()` returns a caller-controlled deferred so a test can interleave events
 * with in-flight updates and assert single-flight / coalescing behavior.
 */
class ControllableTarget implements AutoUpdateTarget {
  calls = 0;
  private resolvers: Array<(o: UpdateOutcome) => void> = [];
  update(_policy: string): Promise<UpdateOutcome> {
    this.calls += 1;
    return new Promise<UpdateOutcome>((resolve) => this.resolvers.push(resolve));
  }
  /** Resolve the oldest in-flight update with the given outcome. */
  async settle(outcome: UpdateOutcome): Promise<void> {
    const resolve = this.resolvers.shift();
    resolve?.(outcome);
    await flush();
  }
  get inFlight(): number {
    return this.resolvers.length;
  }
}

describe("AutoUpdater", () => {
  it("runs an update on a matching version event", async () => {
    const target = new ControllableTarget();
    const outcomes: UpdateOutcome[] = [];
    const updater = new AutoUpdater({ target, projectId: "proj", onUpdate: (o) => outcomes.push(o) });

    updater.notify(ev({ version: "v2" }));
    expect(target.calls).toBe(1);
    await target.settle({ status: "UP_TO_DATE", version: "v2" });
    expect(outcomes).toEqual([{ status: "UP_TO_DATE", version: "v2" }]);
  });

  it("ignores events for other projects and branches", async () => {
    const target = new ControllableTarget();
    const updater = new AutoUpdater({ target, projectId: "proj", branch: "trunk" });

    updater.notify(ev({ projectId: "other", version: "v2" }));
    updater.notify(ev({ branch: "feature", version: "v2" }));
    await flush();
    expect(target.calls).toBe(0);

    updater.notify(ev({ branch: "trunk", version: "v2" }));
    expect(target.calls).toBe(1);
  });

  it("skips a version it already reconciled to", async () => {
    const target = new ControllableTarget();
    const updater = new AutoUpdater({ target, projectId: "proj" });

    updater.notify(ev({ version: "v5" }));
    await target.settle({ status: "UP_TO_DATE", version: "v5" });
    expect(target.calls).toBe(1);

    updater.notify(ev({ version: "v5" })); // duplicate event for the version we just pulled
    await flush();
    expect(target.calls).toBe(1); // skipped

    updater.notify(ev({ version: "v6" })); // a newer version does trigger
    expect(target.calls).toBe(2);
  });

  it("is single-flight: coalesces a burst into one trailing catch-up", async () => {
    const target = new ControllableTarget();
    const outcomes: Array<UpdateOutcome> = [];
    const events: Array<VersionEvent | null> = [];
    const updater = new AutoUpdater({
      target,
      projectId: "proj",
      onUpdate: (o, e) => {
        outcomes.push(o);
        events.push(e);
      },
    });

    updater.notify(ev({ version: "v2" })); // starts update #1
    expect(target.calls).toBe(1);
    updater.notify(ev({ version: "v3" })); // in flight → queued
    updater.notify(ev({ version: "v4" })); // still in flight → stays coalesced (no third call)
    expect(target.calls).toBe(1);
    expect(target.inFlight).toBe(1);

    await target.settle({ status: "UP_TO_DATE", version: "v2" }); // #1 done → one trailing catch-up runs
    expect(target.calls).toBe(2);
    await target.settle({ status: "UP_TO_DATE", version: "v4" });
    expect(target.calls).toBe(2); // no further runs; the burst collapsed to exactly two updates

    expect(outcomes.map((o) => o.version)).toEqual(["v2", "v4"]);
    expect(events[0]).toEqual(ev({ version: "v2" })); // first run carries its event
    expect(events[1]).toBeNull(); // the coalesced catch-up is not tied to one event
  });

  it("defers via the admission gate and re-tries on the next event", async () => {
    const target = new ControllableTarget();
    const deferred: VersionEvent[] = [];
    let admit = false;
    const updater = new AutoUpdater({
      target,
      projectId: "proj",
      canUpdate: () => admit,
      onDeferred: (e) => deferred.push(e),
    });

    updater.notify(ev({ version: "v2" })); // gate closed → deferred
    await flush();
    expect(target.calls).toBe(0);
    expect(deferred).toEqual([ev({ version: "v2" })]);

    admit = true;
    updater.notify(ev({ version: "v3" })); // gate open → runs (after the async gate resolves)
    await flush();
    expect(target.calls).toBe(1);
    await target.settle({ status: "UP_TO_DATE", version: "v3" });
  });

  it("reports an update error without wedging (a later event still runs)", async () => {
    const errors: unknown[] = [];
    let mode: "throw" | "ok" = "throw";
    const target: AutoUpdateTarget = {
      update: () => (mode === "throw" ? Promise.reject(new Error("offline")) : Promise.resolve({ status: "UP_TO_DATE", version: "v9" })),
    };
    const updater = new AutoUpdater({ target, projectId: "proj", onError: (e) => errors.push(e) });

    updater.notify(ev({ version: "v8" }));
    await flush();
    expect((errors[0] as Error).message).toBe("offline");

    mode = "ok";
    updater.notify(ev({ version: "v9" }));
    await flush();
    expect(errors).toHaveLength(1); // no new error — the updater recovered
  });

  it("stops running updates once closed", async () => {
    const target = new ControllableTarget();
    const updater = new AutoUpdater({ target, projectId: "proj" });
    updater.close();
    updater.notify(ev({ version: "v2" }));
    updater.poke();
    await flush();
    expect(target.calls).toBe(0);
  });
});

describe("workspaceClientTarget", () => {
  it("drives the worker-hosted update via call()", async () => {
    const seen: unknown[][] = [];
    const client = {
      call<T>(method: string, ...args: unknown[]): Promise<T> {
        seen.push([method, ...args]);
        return Promise.resolve({ status: "UP_TO_DATE", version: "v1" } as unknown as T);
      },
    };
    const target = workspaceClientTarget(client);
    const outcome = await target.update("PreferLocal");
    expect(outcome).toEqual({ status: "UP_TO_DATE", version: "v1" });
    expect(seen).toEqual([["update", "PreferLocal"]]);
  });
});

// --- integration with a real VersionEventStream over a fake EventSource -------------------------------------------

class FakeEventSource {
  static instances: FakeEventSource[] = [];
  onopen: ((event: unknown) => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onerror: ((event: unknown) => void) | null = null;
  closed = false;
  constructor(readonly url: string) {
    FakeEventSource.instances.push(this);
  }
  close(): void {
    this.closed = true;
  }
  emit(data: string): void {
    this.onmessage?.({ data });
  }
}

describe("startAutoUpdate", () => {
  beforeEach(() => (FakeEventSource.instances = []));
  afterEach(() => (FakeEventSource.instances = []));

  it("auto-updates when the version-event stream delivers an event, and close() tears down both", async () => {
    const mf = mockFetch(() => ({ json: { ticket: "tkt-0", expiresInSeconds: 60 } }));
    const transport = new VellumTransport({ baseUrl: "https://vellum.example", fetch: mf.fetch });
    const realtime = new Realtime(transport, {
      eventSourceFactory: (url) => new FakeEventSource(url) as unknown as EventSource,
    });

    const target = new ControllableTarget();
    const running = startAutoUpdate(realtime, { target, projectId: "proj" });
    await flush(); // let the stream mint a ticket + open

    const es = FakeEventSource.instances[0]!;
    es.emit(JSON.stringify(ev({ version: "v2" })));
    expect(target.calls).toBe(1);
    await target.settle({ status: "UP_TO_DATE", version: "v2" });

    running.close();
    expect(es.closed).toBe(true);
    es.emit(JSON.stringify(ev({ version: "v3" }))); // after close — ignored
    await flush();
    expect(target.calls).toBe(1);
  });
});
