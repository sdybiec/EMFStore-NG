import { describe, expect, it } from "vitest";
import { MemoryWorkspaceStore } from "../src/workspace/store.js";
import { MemoryPendingLogStore } from "../src/pending/store.js";
import { loopback } from "../src/runtime/protocol.js";
import { WorkspaceClient } from "../src/runtime/client.js";
import { serveEngine } from "../src/runtime/host.js";
import { type LockManagerLike } from "../src/runtime/locks.js";
import {
  WorkspaceHost,
  createWorkspaceHostEngine,
  WORKSPACE_HOST_MUTATING_METHODS,
  type SyncEndpoint,
  type ChangePackageBody,
  type WireLog,
} from "../src/runtime/workspace-host.js";
import { FakeBundle } from "./fake-engine.js";
import { ConflictError, LeaseExpiredError, LockUnavailableError } from "../src/errors.js";

const decoder = new TextDecoder();

/** A scriptable in-memory server transport, recording the commit body it received. */
class FakeEndpoint implements SyncEndpoint {
  head = "v0";
  incoming: unknown = [];
  committed: { base: string; body: ChangePackageBody; log: WireLog } | null = null;
  checkoutState: { project: unknown; version: string } = { project: { elements: ["srv"] }, version: "v0" };
  checkouts = 0;
  protected seq = 0;
  calls: string[] = []; // records method-call order, to assert commit-first reconcile

  async headOf(): Promise<string> {
    this.calls.push("headOf");
    return this.head;
  }
  async getChanges(): Promise<unknown> {
    this.calls.push("getChanges");
    return this.incoming;
  }
  async checkout(): Promise<{ project: unknown; version: string }> {
    this.checkouts += 1;
    return this.checkoutState;
  }
  checkoutVersionArgs: string | null = null;
  async checkoutVersion(_projectId: string, version: string): Promise<{ project: unknown; version: string }> {
    this.checkoutVersionArgs = version;
    return { project: { elements: ["old"] }, version };
  }
  shared: { initial: unknown; log: WireLog } | null = null;
  async share(_projectId: string, initial: unknown, log: WireLog): Promise<{ version: string }> {
    this.shared = { initial, log };
    return { version: "v1" };
  }
  keys: Array<string | undefined> = [];
  failNext = 0; // reject the next N commits with a ConflictError (stale base) — the ack never records anything server-side
  async commit(
    _projectId: string,
    branch: string,
    expectedBase: string,
    changePackage: ChangePackageBody,
    log: WireLog,
    options?: { idempotencyKey?: string },
  ): Promise<{ version: string; branch: string; sequence: number }> {
    this.calls.push("commit");
    this.keys.push(options?.idempotencyKey);
    if (this.failNext > 0) {
      this.failNext -= 1;
      throw new ConflictError("stale base", 409);
    }
    this.committed = { base: expectedBase, body: changePackage, log };
    return { version: `v${++this.seq + 1}`, branch, sequence: this.seq };
  }
}

/**
 * A {@link FakeEndpoint} that also serves the server's `sync` lock, so the locked path can be driven.
 *
 * Separate from the base fake on purpose: the lock verbs are optional on {@link SyncEndpoint}, and a test that an
 * endpoint *without* them is refused rather than silently unlocked needs one that genuinely lacks them.
 */
class LockingEndpoint extends FakeEndpoint {
  heldBy: string | null = null;
  renewals = 0;
  /** After this many renewals, the lease is treated as lost — a competitor took the project. */
  loseLeaseAfterRenewals = Number.POSITIVE_INFINITY;
  /** How long the read-latest step takes, so a slow section can be driven rather than waited for. */
  stallMillis = 0;
  private lost = false;

  /**
   * The update's read-latest round trip is the slow step in a real locked sync, so that is where the stall belongs.
   *
   * `headOf` rather than `getChanges`, because the host skips the span fetch entirely when it is already at head —
   * a stall there would silently never run, and the test would pass for the wrong reason.
   */
  override async headOf(): Promise<string> {
    if (this.stallMillis > 0) {
      await new Promise((resolve) => setTimeout(resolve, this.stallMillis));
    }
    return super.headOf();
  }

  async acquireLock(): Promise<unknown> {
    this.calls.push("acquireLock");
    this.heldBy = "me";
    return { id: "lock-1" };
  }

  async renewLock(): Promise<unknown> {
    this.calls.push("renewLock");
    this.renewals += 1;
    if (this.renewals >= this.loseLeaseAfterRenewals) {
      this.lost = true;
      this.heldBy = "someone-else";
      throw new LockUnavailableError("lease lost", 423);
    }
    return { id: "lock-1" };
  }

  async releaseLock(): Promise<void> {
    this.calls.push("releaseLock");
    this.heldBy = null;
  }

  /** Once the lease is lost, the server refuses this client's commit as LOCKED — the case the diagnosis names. */
  override async commit(
    projectId: string,
    branch: string,
    expectedBase: string,
    changePackage: ChangePackageBody,
    log: WireLog,
    options?: { idempotencyKey?: string },
  ): Promise<{ version: string; branch: string; sequence: number }> {
    if (this.lost) {
      this.calls.push("commit");
      throw new ConflictError("project is locked by another client's sync", 409, "locked");
    }
    return super.commit(projectId, branch, expectedBase, changePackage, log, options);
  }
}

class SerializingLocks implements LockManagerLike {
  readonly log: string[] = [];
  private readonly tail = new Map<string, Promise<unknown>>();
  request<T>(name: string, _o: { mode?: "exclusive" | "shared" }, cb: () => Promise<T>): Promise<T> {
    const prior = this.tail.get(name) ?? Promise.resolve();
    const run = prior.then(async () => {
      this.log.push(`acquire:${name}`);
      try {
        return await cb();
      } finally {
        this.log.push(`release:${name}`);
      }
    });
    this.tail.set(name, run.then(() => undefined, () => undefined));
    return run;
  }
}

function makeHost(store = new MemoryWorkspaceStore(), log = new MemoryPendingLogStore(), endpoint = new FakeEndpoint(), newCommitToken?: () => string) {
  const host = new WorkspaceHost({ bundle: new FakeBundle(), store, pendingLog: log, endpoint, projectId: "proj", ...(newCommitToken ? { newCommitToken } : {}) });
  return { host, store, log, endpoint };
}

/** A deterministic token minter for the idempotency-token lifecycle tests: tok-1, tok-2, … */
function tokenSequence() {
  let n = 0;
  return () => `tok-${++n}`;
}

describe("WorkspaceHost — async stores around the session", () => {
  it("open (fresh) initializes and persists the base snapshot + header", async () => {
    const { host, store, log } = makeHost();
    await host.open({ elements: [] }, "v0");
    expect(decoder.decode((await store.readSnapshot(store.projectSlot("proj")))!)).toBe(JSON.stringify({ elements: [] }));
    expect(log.readHeader()).toEqual({ projectId: "proj", baseVersion: "v0", commitToken: null });
    expect(host.baseVersion()).toBe("v0");
  });

  it("share creates the project on the server and opens the local workspace at its first version", async () => {
    const { host, store, endpoint } = makeHost();
    const out = await host.share({ elements: ["seed"] }, "first commit");
    expect(out).toEqual({ version: "v1" });
    // sent the initial state + a null-timestamp log (the server stamps the time)
    expect(endpoint.shared).toEqual({
      initial: { elements: ["seed"] },
      log: { author: "browser", timestamp: null, message: "first commit" },
    });
    expect(host.baseVersion()).toBe("v1");
    expect(host.project()).toEqual({ base: { elements: ["seed"] }, pending: [] });
    expect(decoder.decode((await store.readSnapshot(store.projectSlot("proj")))!)).toBe(
      JSON.stringify({ elements: ["seed"] }),
    );
  });

  it("share refuses when a workspace already exists locally", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const first = makeHost(store, log);
    await first.host.open({ elements: [] }, "v0");

    const second = makeHost(store, log);
    await expect(second.host.share({ elements: [] })).rejects.toThrow(/already exists locally/);
    expect(second.endpoint.shared).toBeNull(); // never hit the server
  });

  it("checkout materializes server state into a fresh workspace", async () => {
    const { host, store, endpoint } = makeHost();
    endpoint.checkoutState = { project: { elements: ["book"] }, version: "v7" };

    await host.checkout();
    expect(endpoint.checkouts).toBe(1);
    expect(host.baseVersion()).toBe("v7");
    expect(host.project()).toEqual({ base: { elements: ["book"] }, pending: [] });
    // persisted, so a reopen recovers without another fetch
    expect(decoder.decode((await store.readSnapshot(store.projectSlot("proj")))!)).toBe(
      JSON.stringify({ elements: ["book"] }),
    );
  });

  it("checkoutVersion opens the project at a past version", async () => {
    const { host, endpoint } = makeHost();
    const out = await host.checkoutVersion("v3");
    expect(endpoint.checkoutVersionArgs).toBe("v3");
    expect(out).toEqual({ version: "v3" });
    expect(host.baseVersion()).toBe("v3");
    expect(host.project()).toEqual({ base: { elements: ["old"] }, pending: [] });
  });

  it("checkoutVersion refuses when a workspace already exists locally", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const first = makeHost(store, log);
    await first.host.open({ elements: [] }, "v0");
    const second = makeHost(store, log);
    await expect(second.host.checkoutVersion("v1")).rejects.toThrow(/already exists locally/);
  });

  it("forget clears the pending log, deletes the snapshot, and drops the session", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const { host } = makeHost(store, log);
    await host.open({ elements: ["seed"] }, "v0");
    await host.record([{ op: "edit" }]);

    await host.forget();
    expect(await store.readSnapshot(store.projectSlot("proj"))).toBeNull(); // snapshot dropped
    expect(log.readAll()).toEqual([]); // pending log cleared
    expect(() => host.hasPending()).toThrow(/not opened/); // session dropped

    // a fresh host over the same stores finds nothing local — checkout re-fetches from the server.
    const reopened = makeHost(store, log);
    await reopened.host.checkout();
    expect(reopened.endpoint.checkouts).toBe(1);
  });

  it("revert discards pending edits, keeps the checkout, and clears the durable log + token", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const { host } = makeHost(store, log);
    await host.open({ elements: ["seed"] }, "v0");
    await host.record([{ op: "edit1" }, { op: "edit2" }]);
    expect(host.hasPending()).toBe(true);

    await host.revert();

    expect(host.hasPending()).toBe(false); // in-memory edits gone
    expect(host.baseVersion()).toBe("v0"); // still checked out at the same base (unlike forget)
    expect(host.project()).toEqual({ base: { elements: ["seed"] }, pending: [] });
    expect(log.readAll()).toEqual([]); // durable pending log cleared
    expect(log.readHeader()).toEqual({ projectId: "proj", baseVersion: "v0", commitToken: null });

    // survives a reload: a fresh host over the same stores recovers a clean workspace.
    const reopened = makeHost(store, log);
    await reopened.host.open();
    expect(reopened.host.pending()).toEqual([]);
    expect(reopened.host.baseVersion()).toBe("v0");
  });

  it("revert clears an in-flight commit token, so the next batch mints a fresh one", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const { host, endpoint } = makeHost(store, log, new FakeEndpoint(), tokenSequence());
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "a" }]);
    endpoint.failNext = 1;
    await expect(host.commit("m")).rejects.toThrow("stale base"); // tok-1 is now durable in the header
    expect(log.readHeader()?.commitToken).toBe("tok-1");

    await host.revert(); // discards the edits AND the stuck token

    expect(host.hasPending()).toBe(false);
    expect(log.readHeader()?.commitToken).toBeNull();
    // the next batch commits under a FRESH token, not the reverted tok-1
    await host.record([{ op: "b" }]);
    await host.commit("m2");
    expect(endpoint.keys).toEqual(["tok-1", "tok-2"]);
  });

  it("revert is a no-op on a clean workspace", async () => {
    const { host } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.revert();
    expect(host.hasPending()).toBe(false);
    expect(host.baseVersion()).toBe("v0");
  });

  it("pendingCommit surfaces the in-flight token; clearStuckCommit drops it but keeps the edits", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const { host, endpoint } = makeHost(store, log, new FakeEndpoint(), tokenSequence());
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "a" }]);

    expect(host.pendingCommit()).toBeNull(); // no token minted yet
    endpoint.failNext = 1;
    await expect(host.commit("m")).rejects.toThrow("stale base"); // mints + persists tok-1, kept on rejection

    expect(host.pendingCommit()).toEqual({ token: "tok-1", baseVersion: "v0", pendingOperations: 1 });
    expect(log.readHeader()?.commitToken).toBe("tok-1");

    // clear the stuck token — the pending edits survive, unlike revert
    expect(await host.clearStuckCommit()).toBe(true);
    expect(host.pendingCommit()).toBeNull();
    expect(log.readHeader()?.commitToken).toBeNull();
    expect(host.hasPending()).toBe(true); // edits kept
    expect(await host.clearStuckCommit()).toBe(false); // nothing to clear now

    // the next commit mints a FRESH token (tok-2), not the cleared tok-1
    await host.commit("m2");
    expect(endpoint.keys).toEqual(["tok-1", "tok-2"]);
  });

  it("usage reports pending op count/bytes and the snapshot size", async () => {
    const { host, log } = makeHost();
    await host.open({ elements: ["seed"] }, "v0");
    await host.record([{ op: "a" }, { op: "bb" }]);

    const usage = await host.usage();
    expect(usage.projectId).toBe("proj");
    expect(usage.baseVersion).toBe("v0");
    expect(usage.pendingOps).toBe(2);
    expect(usage.hasPending).toBe(true);
    // pendingBytes is the sum of the durable log record payloads (the raw op bytes).
    const expectedPendingBytes = log.readAll().reduce((n, r) => n + r.byteLength, 0);
    expect(usage.pendingBytes).toBe(expectedPendingBytes);
    expect(usage.pendingBytes).toBeGreaterThan(0);
    // snapshotBytes matches the persisted base snapshot.
    expect(usage.snapshotBytes).toBe(new TextEncoder().encode(JSON.stringify({ elements: ["seed"] })).byteLength);

    // after a revert the pending accounting is zero; the snapshot remains.
    await host.revert();
    const clean = await host.usage();
    expect(clean.pendingOps).toBe(0);
    expect(clean.pendingBytes).toBe(0);
    expect(clean.hasPending).toBe(false);
    expect(clean.snapshotBytes).toBeGreaterThan(0);
  });

  it("checkout recovers an existing local workspace instead of re-fetching (no clobber)", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const first = makeHost(store, log);
    await first.host.open({ elements: ["local"] }, "v3");
    await first.host.record([{ op: "unsaved" }]);

    const second = makeHost(store, log); // a new tab checks out the same project it already has locally
    await second.host.checkout();
    expect(second.endpoint.checkouts).toBe(0); // no server round-trip
    expect(second.host.baseVersion()).toBe("v3");
    expect(second.host.pending()).toEqual([{ op: "unsaved" }]); // local edits preserved
  });

  it("record appends each edit durably to the pending log", async () => {
    const { host, log } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "a" }, { op: "b" }]);
    const records = log.readAll().map((r) => JSON.parse(decoder.decode(r)));
    expect(records).toEqual([{ op: "a" }, { op: "b" }]);
    expect(host.hasPending()).toBe(true);
  });

  it("recovers the working state on reopen from the persisted snapshot + pending log (crash recovery)", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const first = makeHost(store, log);
    await first.host.open({ elements: ["seed"] }, "v0");
    await first.host.record([{ op: "edit1" }]);

    // A fresh host over the SAME durable stores (a new tab / a reload) recovers without the server.
    const second = makeHost(store, log);
    await second.host.open(); // no initialBase — recover from snapshot
    expect(second.host.baseVersion()).toBe("v0");
    expect(second.host.pending()).toEqual([{ op: "edit1" }]);
    expect(second.host.project()).toEqual({ base: { elements: ["seed"] }, pending: [{ op: "edit1" }] });
  });

  it("update pulls from the endpoint, reconciles, and flushes the new base snapshot + rebased log", async () => {
    const { host, store, log, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "local" }]);
    endpoint.head = "v1";
    endpoint.incoming = [{ op: "remote" }];

    const out = await host.update("PreferLocal");
    expect(out).toMatchObject({ status: "MERGED", version: "v1" });
    expect(host.baseVersion()).toBe("v1");
    // snapshot is the new base state (baseProject), pending log holds the rebased edits.
    expect(decoder.decode((await store.readSnapshot(store.projectSlot("proj")))!)).toBe(JSON.stringify({ head: "v1", from: { elements: [] } }));
    expect(log.readAll().map((r) => JSON.parse(decoder.decode(r)))).toEqual([{ op: "remote" }]);
    expect(log.readHeader()?.baseVersion).toBe("v1");
  });

  it("previewUpdate is a dry run: reports the outcome without mutating the workspace", async () => {
    const { host, store, log, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "local" }]);
    endpoint.head = "v1";
    endpoint.incoming = [{ op: "remote" }];

    const snapshotBefore = decoder.decode((await store.readSnapshot(store.projectSlot("proj")))!);

    const preview = await host.previewUpdate("AbortOnHardConflict");
    expect(preview).toMatchObject({ status: "ABORTED", version: "v1", decisionCount: 1 });
    expect(preview.conflicts).toEqual([{ local: [{ op: "local" }], incoming: [{ op: "remote" }] }]);

    // nothing changed: base, pending, snapshot, and the (empty) conflict inbox are all as before.
    expect(host.baseVersion()).toBe("v0");
    expect(host.pending()).toEqual([{ op: "local" }]);
    expect(host.conflicts()).toEqual([]);
    expect(log.readHeader()?.baseVersion).toBe("v0");
    expect(decoder.decode((await store.readSnapshot(store.projectSlot("proj")))!)).toBe(snapshotBefore);
  });

  it("previewUpdate short-circuits to UP_TO_DATE at head (no fetch)", async () => {
    const { host, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    endpoint.head = "v0";
    expect(await host.previewUpdate("PreferLocal")).toEqual({ status: "UP_TO_DATE", version: "v0", decisionCount: 0, conflicts: [] });
  });

  it("surfaces the conflict inbox on an aborted update, then resolves it", async () => {
    const { host, store, log, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "local" }]);
    endpoint.head = "v1";
    endpoint.incoming = [{ op: "remote" }];

    const aborted = await host.update("AbortOnHardConflict");
    expect(aborted).toMatchObject({ status: "ABORTED", version: "v1" });
    expect(host.baseVersion()).toBe("v0"); // not rebased

    const inbox = host.conflicts() as Array<{ local: unknown[]; incoming: unknown[] }>;
    expect(inbox).toEqual([{ local: [{ op: "local" }], incoming: [{ op: "remote" }] }]);

    const resolved = await host.resolve("PreferIncoming");
    expect(resolved).toMatchObject({ status: "MERGED", version: "v1" });
    expect(host.baseVersion()).toBe("v1"); // rebased on resolve
    expect(host.conflicts()).toEqual([]); // inbox cleared
    // the resolve flushed the new base snapshot + rebased pending log
    expect(log.readHeader()?.baseVersion).toBe("v1");
    expect(decoder.decode((await store.readSnapshot(store.projectSlot("proj")))!)).toBe(JSON.stringify({ head: "v1", from: { elements: [] } }));
  });

  it("conflicts is empty and resolve is UP_TO_DATE when nothing is pending", async () => {
    const { host } = makeHost();
    await host.open({ elements: [] }, "v0");
    expect(host.conflicts()).toEqual([]);
    expect(await host.resolve("PreferLocal")).toMatchObject({ status: "UP_TO_DATE", version: "v0" });
  });

  it("update short-circuits when already at head (no fetch, no flush)", async () => {
    const { host, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    endpoint.head = "v0";
    expect(await host.update("PreferLocal")).toEqual({ status: "UP_TO_DATE", version: "v0" });
  });

  it("commit sends the change package, confirms locally, and flushes", async () => {
    const { host, store, log, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "local" }]);

    const out = await host.commit("my message");
    expect(out.status).toBe("COMMITTED");
    // The commit body is the WireCodec envelope; the top-level log mirrors the change package's logMessage.
    const wireLog = { author: "browser", timestamp: null, message: "my message" };
    expect(endpoint.committed).toEqual({
      base: "v0",
      body: { operations: [{ op: "local" }], logMessage: wireLog },
      log: wireLog,
    });
    expect(host.hasPending()).toBe(false);
    expect(host.baseVersion()).toBe(out.version);
    expect(log.readAll()).toEqual([]); // cleared after commit
    expect(log.readHeader()?.baseVersion).toBe(out.version);
    void store;
  });

  it("commit is a no-op on a clean workspace", async () => {
    const { host, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    expect(await host.commit("x")).toEqual({ status: "NOTHING_TO_COMMIT", version: "v0" });
    expect(endpoint.committed).toBeNull();
  });
});

describe("WorkspaceHost — commit idempotency token (spec §14.3)", () => {
  it("mints a token, persists it write-ahead, sends it as the idempotency key, and clears it on success", async () => {
    const { host, log, endpoint } = makeHost(undefined, undefined, undefined, tokenSequence());
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "a" }]);
    await host.commit("m");
    expect(endpoint.keys).toEqual(["tok-1"]); // the durable token rode along as X-Idempotency-Key
    expect(log.readHeader()?.commitToken).toBeNull(); // cleared on the confirmed commit
  });

  it("reuses the SAME token across a rejected retry (the server never recorded a rejected commit)", async () => {
    const { host, endpoint } = makeHost(undefined, undefined, undefined, tokenSequence());
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "a" }]);
    endpoint.failNext = 1;
    await expect(host.commit("m")).rejects.toThrow("stale base"); // first attempt fails — token kept
    await host.commit("m"); // retry
    expect(endpoint.keys).toEqual(["tok-1", "tok-1"]); // exactly-once: the retry dedups to the same key
  });

  it("mints a FRESH token for the next batch after a confirmed commit", async () => {
    const { host, endpoint } = makeHost(undefined, undefined, undefined, tokenSequence());
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "a" }]);
    await host.commit("first");
    await host.record([{ op: "b" }]);
    await host.commit("second");
    expect(endpoint.keys).toEqual(["tok-1", "tok-2"]);
  });

  it("recovers the durable token across a restart and reuses it (no re-mint)", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const first = makeHost(store, log, new FakeEndpoint(), tokenSequence());
    await first.host.open({ elements: [] }, "v0");
    await first.host.record([{ op: "a" }]);
    first.endpoint.failNext = 1;
    await expect(first.host.commit("m")).rejects.toThrow(); // token tok-1 is now durable in the header
    expect(log.readHeader()?.commitToken).toBe("tok-1");

    // A fresh host over the SAME durable stores (a reload after the lost ack) must reuse the recovered token, not mint.
    const second = makeHost(store, log, new FakeEndpoint(), () => "tok-FRESH");
    await second.host.open();
    await second.host.commit("m");
    expect(second.endpoint.keys).toEqual(["tok-1"]); // the recovered token, NOT "tok-FRESH"
  });

  it("normalizes away a lingering token over empty pending on recovery (crash between clearing pending and token)", async () => {
    const store = new MemoryWorkspaceStore();
    const log = new MemoryPendingLogStore();
    const first = makeHost(store, log, new FakeEndpoint(), tokenSequence());
    await first.host.open({ elements: [] }, "v0");
    await first.host.record([{ op: "a" }]);
    await first.host.commit("m"); // pending cleared, token cleared, snapshot persisted
    // Simulate a crash between clearing the pending log and clearing the token: an empty log with a lingering token.
    log.writeHeader({ projectId: "proj", baseVersion: "v2", commitToken: "stale" });

    const second = makeHost(store, log, new FakeEndpoint(), () => "tok-FRESH");
    await second.host.open(); // empty pending + a token → normalize the token to null
    await second.host.record([{ op: "b" }]);
    await second.host.commit("m");
    expect(second.endpoint.keys).toEqual(["tok-FRESH"]); // a fresh token, not the stale "stale"
  });
});

describe("WorkspaceHost — commitWithRebase (commit-first optimistic push, spec §7.1)", () => {
  it("commits first on a clean base and reports phase \"commit\" — no update round-trip precedes the commit", async () => {
    const { host, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "local" }]);

    const out = await host.commitWithRebase("m");
    expect(out).toEqual({ phase: "commit", commit: { status: "COMMITTED", version: host.baseVersion() } });
    // Commit-FIRST: the very first server call is the commit, not a headOf/getChanges reconcile — this ordering is what
    // lets the durable idempotency token dedup our own already-committed change before an update could double-apply it.
    expect(endpoint.calls[0]).toBe("commit");
    expect(endpoint.calls).toEqual(["commit"]);
    expect(host.hasPending()).toBe(false);
  });

  it("returns phase \"commit\" for nothing-to-commit without touching the server", async () => {
    const { host, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    expect(await host.commitWithRebase("m")).toEqual({ phase: "commit", commit: { status: "NOTHING_TO_COMMIT", version: "v0" } });
    expect(endpoint.calls).toEqual([]);
  });

  it("rebases on a stale base: commit → ConflictError → update → retry commit → phase \"commit\"", async () => {
    const { host, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "local" }]);
    endpoint.failNext = 1; // first commit rejects: the server head has advanced under us
    endpoint.head = "v1";
    endpoint.incoming = [{ op: "remote" }];

    const out = await host.commitWithRebase("m", "PreferLocal");
    expect(out.phase).toBe("commit");
    expect(out).toMatchObject({ phase: "commit", commit: { status: "COMMITTED" } });
    // The failed commit came first, then the reconcile (headOf + getChanges), then the successful retry commit.
    expect(endpoint.calls).toEqual(["commit", "headOf", "getChanges", "commit"]);
    expect(host.baseVersion()).toBe(out.phase === "commit" ? out.commit.version : "");
    expect(host.hasPending()).toBe(false);
  });

  it("stops at phase \"update\" when the rebase aborts on a hard conflict (caller resolves, then calls again)", async () => {
    const { host, endpoint } = makeHost();
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "local" }]);
    endpoint.failNext = 1;
    endpoint.head = "v1";
    endpoint.incoming = [{ op: "remote" }];

    const out = await host.commitWithRebase("m", "AbortOnHardConflict");
    expect(out).toMatchObject({ phase: "update", update: { status: "ABORTED", version: "v1" } });
    expect(host.baseVersion()).toBe("v0"); // not rebased — the local edits still sit on the old base
    expect(host.conflicts()).toEqual([{ local: [{ op: "local" }], incoming: [{ op: "remote" }] }]);
    // Then the caller resolves and calls commitWithRebase again — this time it commits on the rebased base.
    const resumed = await host.resolve("PreferLocal");
    expect(resumed).toMatchObject({ status: "MERGED", version: "v1" });
    const out2 = await host.commitWithRebase("m", "AbortOnHardConflict");
    expect(out2).toMatchObject({ phase: "commit", commit: { status: "COMMITTED" } });
  });

  it("reuses the same idempotency token across the rebase (exactly-once on ack-loss recovery)", async () => {
    const { host, endpoint } = makeHost(undefined, undefined, undefined, tokenSequence());
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "local" }]);
    endpoint.failNext = 1;
    endpoint.head = "v1";
    endpoint.incoming = [{ op: "remote" }];

    await host.commitWithRebase("m", "PreferLocal");
    // Both commit attempts carried the SAME durable token: the server dedups our own change instead of appending twice.
    expect(endpoint.keys).toEqual(["tok-1", "tok-1"]);
  });
});

describe("WorkspaceHost over the worker runtime", () => {
  it("serves the SDK verbs, mutations under the write lock and reads without", async () => {
    const locks = new SerializingLocks();
    const { host, endpoint } = makeHost();
    const [main, worker] = loopback();
    serveEngine(worker, createWorkspaceHostEngine(host), {
      mutatingMethods: WORKSPACE_HOST_MUTATING_METHODS,
      workspaceId: "proj",
      locks,
    });
    const client = new WorkspaceClient(main);

    await client.call("open", { elements: [] }, "v0");
    await client.call("record", [{ op: "a" }]);
    endpoint.head = "v1";
    endpoint.incoming = [{ op: "r" }];
    await client.call("update", "PreferLocal");
    await client.call("commit", "msg");
    expect(locks.log.filter((e) => e === "acquire:vellum:writer:proj")).toHaveLength(4); // open, record, update, commit

    locks.log.length = 0;
    expect(await client.call("baseVersion")).toBeTypeOf("string");
    await client.call("project");
    await client.call("pending");
    await client.call("hasPending");
    expect(locks.log).toEqual([]); // reads never lock
  });

  it("drives commitWithRebase through the RPC channel under the write lock (rebase on a stale base)", async () => {
    const locks = new SerializingLocks();
    const { host, endpoint } = makeHost();
    const [main, worker] = loopback();
    serveEngine(worker, createWorkspaceHostEngine(host), {
      mutatingMethods: WORKSPACE_HOST_MUTATING_METHODS,
      workspaceId: "proj",
      locks,
    });
    const client = new WorkspaceClient(main);

    await client.call("open", { elements: [] }, "v0");
    await client.call("record", [{ op: "local" }]);
    endpoint.failNext = 1; // first commit rejects (stale base): the server advanced under us
    endpoint.head = "v1";
    endpoint.incoming = [{ op: "remote" }];

    locks.log.length = 0;
    // The commit-first loop crosses the worker boundary: commit → ConflictError → update → retry, all in one RPC call.
    const out = await client.call<{ phase: string; commit?: { status: string } }>("commitWithRebase", "msg", "PreferLocal");
    expect(out).toMatchObject({ phase: "commit", commit: { status: "COMMITTED" } });
    // A single logical mutation — the whole rebase runs inside ONE write-lock acquisition (not one per inner verb).
    expect(locks.log.filter((e) => e === "acquire:vellum:writer:proj")).toHaveLength(1);
    expect(await client.call("hasPending")).toBe(false);
  });
});

describe("WorkspaceHost — locked sync (spec §7.3)", () => {
  /**
   * The lock brackets **both** steps, which is the whole difference from the unlocked `sync`.
   *
   * `WorkspaceFacade.sync` runs update-then-commit as two separate worker calls, so another client can land a commit
   * between them and nothing notices. Asserting the call *order* is what pins that this one does not: acquire before
   * the update, release after the commit, with nothing outside the bracket.
   */
  it("holds the server lock across the update and the commit, and releases it after", async () => {
    const endpoint = new LockingEndpoint();
    const { host } = makeHost(new MemoryWorkspaceStore(), new MemoryPendingLogStore(), endpoint);
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "add" }]);

    const out = await host.syncLocked("locked save");

    expect(out.phase).toBe("commit");
    expect(endpoint.calls[0]).toBe("acquireLock");
    expect(endpoint.calls[endpoint.calls.length - 1]).toBe("releaseLock");
    expect(endpoint.calls).toContain("commit");
    expect(endpoint.heldBy).toBeNull(); // released, not leaked — a leaked lease blocks the project until it expires
  });

  /** The lock is released even when the update aborts on a hard conflict, and nothing is committed. */
  it("releases the lock when a hard conflict stops it before the commit", async () => {
    const endpoint = new LockingEndpoint();
    endpoint.head = "v9";
    endpoint.incoming = [{ op: "conflict" }];
    const { host } = makeHost(new MemoryWorkspaceStore(), new MemoryPendingLogStore(), endpoint);
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "conflict" }]); // the FakeBundle reports a conflict for a matching incoming op

    const out = await host.syncLocked("locked save", "AbortOnHardConflict");

    expect(out.phase).toBe("update");
    expect(endpoint.calls).not.toContain("commit");
    expect(endpoint.heldBy).toBeNull(),
      "a lock held past an aborted update blocks the project for the whole lease, for nothing";
  });

  /**
   * A sync that outlives its lease says so, rather than passing on "the project is locked".
   *
   * Inside the lock this client *is* the owner, so a LOCKED refusal has exactly one cause. The distinction matters
   * because the two need different work: an ordinary lock refusal means wait, and this means the merge was computed
   * against a project this client no longer owned and has to be redone.
   */
  it("names a lost lease instead of reporting a generic lock", async () => {
    const endpoint = new LockingEndpoint();
    endpoint.loseLeaseAfterRenewals = 1; // the first heartbeat finds the project gone
    endpoint.stallMillis = 60; // a section slow enough that a heartbeat lands inside it, as a real one would
    const host = new WorkspaceHost({
      bundle: new FakeBundle(),
      store: new MemoryWorkspaceStore(),
      pendingLog: new MemoryPendingLogStore(),
      endpoint,
      projectId: "proj",
      leaseRenewalMillis: 5,
    });
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "add" }]);

    const lost = await host.syncLocked("locked save").catch((error: unknown) => error);

    expect(lost).toBeInstanceOf(LeaseExpiredError);
    expect((lost as LeaseExpiredError).heldForMillis).toBeGreaterThan(0);
    expect(endpoint.renewals).toBeGreaterThan(0); // vacuous otherwise: no heartbeat, no lease to lose
    expect(endpoint.calls).toContain("releaseLock"); // released even on the failure path
  });

  /** An endpoint that cannot take the lock is refused outright, not silently run unlocked. */
  it("refuses to run unlocked against an endpoint with no lock verbs", async () => {
    const { host } = makeHost(); // the plain FakeEndpoint has no acquireLock
    await host.open({ elements: [] }, "v0");
    await host.record([{ op: "add" }]);

    await expect(host.syncLocked("locked save")).rejects.toThrow(/needs an endpoint that can take the server/);
  });

  /** The verb is served over the worker RPC and runs under the write lock, like every other mutation. */
  it("is a mutating host verb, so it runs under the cross-tab write lock", () => {
    expect(WORKSPACE_HOST_MUTATING_METHODS).toContain("syncLocked");
  });
});
