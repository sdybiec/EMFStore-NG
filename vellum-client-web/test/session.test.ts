import { describe, expect, it, vi } from "vitest";
import {
  MemorySessionStore,
  WebStorageSessionStore,
  rememberSession,
  restoreSession,
  type StorageLike,
} from "../src/auth/session.js";

/** A Map-backed StorageLike, optionally throwing to model private-mode / disabled storage. */
class FakeStorage implements StorageLike {
  private readonly map = new Map<string, string>();
  constructor(private readonly throwing = false) {}
  getItem(key: string): string | null {
    if (this.throwing) throw new Error("storage disabled");
    return this.map.get(key) ?? null;
  }
  setItem(key: string, value: string): void {
    if (this.throwing) throw new Error("storage disabled");
    this.map.set(key, value);
  }
  removeItem(key: string): void {
    if (this.throwing) throw new Error("storage disabled");
    this.map.delete(key);
  }
}

/** A minimal VellumClient stand-in for the session helpers. */
function fakeClient(baseUrl: string, session: string | null = null) {
  let current = session;
  return {
    session: () => current,
    useSession: vi.fn((id: string | null) => {
      current = id;
    }),
    baseUrl: () => baseUrl,
  };
}

describe("MemorySessionStore", () => {
  it("round-trips and clears", async () => {
    const s = new MemorySessionStore();
    expect(await s.load()).toBeNull();
    await s.save({ sessionId: "sess-1", baseUrl: "https://v.example", username: "ada" });
    expect(await s.load()).toEqual({ sessionId: "sess-1", baseUrl: "https://v.example", username: "ada" });
    await s.clear();
    expect(await s.load()).toBeNull();
  });
});

describe("WebStorageSessionStore", () => {
  it("persists to and reads from the backing storage", async () => {
    const backing = new FakeStorage();
    await new WebStorageSessionStore(backing).save({ sessionId: "sess-1", baseUrl: "https://v.example" });
    // a fresh instance over the same storage reads it back (the reload path)
    expect(await new WebStorageSessionStore(backing).load()).toEqual({ sessionId: "sess-1", baseUrl: "https://v.example" });
  });

  it("clear removes the entry", async () => {
    const backing = new FakeStorage();
    const store = new WebStorageSessionStore(backing);
    await store.save({ sessionId: "sess-1" });
    await store.clear();
    expect(await store.load()).toBeNull();
  });

  it("reads a corrupt or session-less entry as nothing stored", async () => {
    const backing = new FakeStorage();
    backing.setItem("vellum.session", "{ not json");
    expect(await new WebStorageSessionStore(backing).load()).toBeNull();
    backing.setItem("vellum.session", JSON.stringify({ baseUrl: "x" })); // no sessionId
    expect(await new WebStorageSessionStore(backing).load()).toBeNull();
  });

  it("degrades to no-op / null when storage throws (private mode)", async () => {
    const store = new WebStorageSessionStore(new FakeStorage(true));
    await expect(store.save({ sessionId: "s" })).resolves.toBeUndefined(); // no throw
    await expect(store.clear()).resolves.toBeUndefined();
    expect(await store.load()).toBeNull();
  });
});

describe("rememberSession / restoreSession", () => {
  it("rememberSession is a no-op without a session, and persists id + baseUrl + username with one", async () => {
    const store = new MemorySessionStore();
    expect(await rememberSession(store, fakeClient("https://v.example", null))).toBe(false);
    expect(await store.load()).toBeNull();

    const client = fakeClient("https://v.example", "sess-9");
    expect(await rememberSession(store, client, { username: "ada" })).toBe(true);
    expect(await store.load()).toEqual({ sessionId: "sess-9", baseUrl: "https://v.example", username: "ada" });
  });

  it("restoreSession adopts a session for the same server", async () => {
    const store = new MemorySessionStore();
    await store.save({ sessionId: "sess-9", baseUrl: "https://v.example" });
    const client = fakeClient("https://v.example");

    const restored = await restoreSession(store, client);
    expect(restored).toEqual({ sessionId: "sess-9", baseUrl: "https://v.example" });
    expect(client.useSession).toHaveBeenCalledWith("sess-9");
    expect(client.session()).toBe("sess-9");
  });

  it("restoreSession refuses a session stored for a different server", async () => {
    const store = new MemorySessionStore();
    await store.save({ sessionId: "sess-9", baseUrl: "https://other.example" });
    const client = fakeClient("https://v.example");

    expect(await restoreSession(store, client)).toBeNull();
    expect(client.useSession).not.toHaveBeenCalled();
  });

  it("restoreSession returns null when nothing is stored", async () => {
    expect(await restoreSession(new MemorySessionStore(), fakeClient("https://v.example"))).toBeNull();
  });
});
