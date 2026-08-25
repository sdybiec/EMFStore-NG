import { describe, expect, it, vi } from "vitest";
import {
  READ_CACHE_CLEAR_MESSAGE,
  READ_CACHE_NAME,
  clearReadCache,
  installReadCache,
  isCacheableReadRequest,
  purgeSupersededCaches,
  readCacheRespond,
  registerReadCache,
  serviceWorkerSupported,
} from "../src/sw/read-cache.js";
import type {
  CacheLike,
  CacheStorageLike,
  RequestLike,
  ResponseLike,
} from "../src/sw/read-cache.js";

const BASE = "https://vellum.example";

/** A minimal request stand-in — the predicate + strategy only read method/url/headers. */
function req(path: string, method = "GET", headers: Record<string, string> = {}): RequestLike {
  const lower: Record<string, string> = {};
  for (const [k, v] of Object.entries(headers)) lower[k.toLowerCase()] = v;
  return {
    method,
    url: path.startsWith("http") ? path : BASE + path,
    headers: { get: (name: string) => lower[name.toLowerCase()] ?? null },
  };
}

/** A response stand-in that records how many times it was cloned (a real Response clones for the cache put). */
function res(ok = true, label = "net"): ResponseLike & { label: string; clones: number } {
  const r = {
    ok,
    label,
    clones: 0,
    clone() {
      r.clones++;
      return { ok, label, clones: 0, clone: () => ({ ok, label }) } as unknown as ResponseLike & {
        label: string;
        clones: number;
      };
    },
  };
  return r;
}

/** An in-memory CacheStorage/Cache pair keyed by request URL. */
function fakeCaches(): CacheStorageLike & { buckets: Map<string, Map<string, ResponseLike>> } {
  const buckets = new Map<string, Map<string, ResponseLike>>();
  const bucket = (name: string): Map<string, ResponseLike> => {
    let b = buckets.get(name);
    if (!b) buckets.set(name, (b = new Map()));
    return b;
  };
  const keyOf = (r: RequestLike | string): string => (typeof r === "string" ? r : r.url);
  return {
    buckets,
    async open(name: string): Promise<CacheLike> {
      const b = bucket(name);
      return {
        async match(request) {
          return b.get(keyOf(request));
        },
        async put(request, response) {
          b.set(keyOf(request), response);
        },
      };
    },
    async delete(name: string): Promise<boolean> {
      return buckets.delete(name);
    },
    async keys(): Promise<string[]> {
      return [...buckets.keys()];
    },
  };
}

describe("isCacheableReadRequest", () => {
  it("accepts the safe idempotent GET reads", () => {
    for (const path of [
      "/projects",
      "/projects/p/head",
      "/projects/p/branches",
      "/projects/p/contentType",
      "/projects/p/metamodel",
      "/projects/p/history",
      "/projects/p/checkout",
      "/projects/p/checkoutVersion",
      "/projects/p/changes",
      "/projects/p/acl",
    ]) {
      expect(isCacheableReadRequest(req(path)), path).toBe(true);
    }
  });

  it("accepts a read regardless of the query string", () => {
    expect(isCacheableReadRequest(req("/projects/p/history?branch=trunk"))).toBe(true);
    expect(isCacheableReadRequest(req("/projects/p%2Fx/checkout?branch=main"))).toBe(true);
  });

  it("rejects mutations and non-GET methods", () => {
    expect(isCacheableReadRequest(req("/projects/p/commit", "POST"))).toBe(false);
    expect(isCacheableReadRequest(req("/projects/p/share", "POST"))).toBe(false);
    expect(isCacheableReadRequest(req("/projects/p/acl/alice", "PUT"))).toBe(false);
    expect(isCacheableReadRequest(req("/projects/p/acl/alice", "DELETE"))).toBe(false);
    expect(isCacheableReadRequest(req("/projects/p/head", "HEAD"))).toBe(false);
  });

  it("rejects auth, health, the per-user ACL write path, and unknown paths", () => {
    expect(isCacheableReadRequest(req("/login", "POST"))).toBe(false);
    expect(isCacheableReadRequest(req("/stream-tickets", "POST"))).toBe(false);
    expect(isCacheableReadRequest(req("/readyz"))).toBe(false);
    expect(isCacheableReadRequest(req("/projects/p/acl/alice"))).toBe(false); // GET on a grant is not a listed read
    expect(isCacheableReadRequest(req("/projects/p/unknown"))).toBe(false);
  });

  it("rejects the SSE version-event stream even though it is a GET", () => {
    expect(isCacheableReadRequest(req("/projects/p/events", "GET", { Accept: "text/event-stream" }))).toBe(false);
  });

  it("misses on a malformed URL rather than throwing", () => {
    expect(isCacheableReadRequest(req("not-a-url"))).toBe(false);
  });
});

describe("readCacheRespond (network-first)", () => {
  it("returns the live response and caches a clone on success", async () => {
    const caches = fakeCaches();
    const live = res(true, "fresh");
    const out = await readCacheRespond(req("/projects"), { fetch: async () => live, caches });
    expect(out).toBe(live);
    expect(live.clones).toBe(1); // a clone went to the cache, the original was returned
    expect(caches.buckets.get(READ_CACHE_NAME)?.get(`${BASE}/projects`)).toBeDefined();
  });

  it("does not cache a non-ok response", async () => {
    const caches = fakeCaches();
    const notFound = res(false, "404");
    const out = await readCacheRespond(req("/projects/p/head"), { fetch: async () => notFound, caches });
    expect(out).toBe(notFound);
    expect(caches.buckets.get(READ_CACHE_NAME)?.size ?? 0).toBe(0);
  });

  it("falls back to the cached copy when the network fails", async () => {
    const caches = fakeCaches();
    const request = req("/projects/p/history");
    // Prime the cache from a first, online request.
    await readCacheRespond(request, { fetch: async () => res(true, "primed"), caches });
    // Now the network is down: the cached copy answers.
    const offline = await readCacheRespond(request, {
      fetch: async () => {
        throw new TypeError("Failed to fetch");
      },
      caches,
    });
    expect((offline as ResponseLike & { label: string }).label).toBe("primed");
  });

  it("re-throws the network error on a cold miss", async () => {
    const caches = fakeCaches();
    const boom = new TypeError("Failed to fetch");
    await expect(
      readCacheRespond(req("/projects"), {
        fetch: async () => {
          throw boom;
        },
        caches,
      }),
    ).rejects.toBe(boom);
  });

  it("honors a custom cache name", async () => {
    const caches = fakeCaches();
    await readCacheRespond(req("/projects"), { fetch: async () => res(), caches, cacheName: "custom-v9" });
    expect(caches.buckets.has("custom-v9")).toBe(true);
    expect(caches.buckets.has(READ_CACHE_NAME)).toBe(false);
  });
});

describe("purgeSupersededCaches", () => {
  it("deletes prior read-cache versions but keeps the current one and foreign caches", async () => {
    const caches = fakeCaches();
    caches.buckets.set("vellum-read-cache-v1", new Map());
    caches.buckets.set("vellum-read-cache-v0", new Map());
    caches.buckets.set("some-other-cache", new Map());
    await purgeSupersededCaches(caches, "vellum-read-cache-v1");
    expect([...caches.buckets.keys()].sort()).toEqual(["some-other-cache", "vellum-read-cache-v1"]);
  });
});

/** A fake service-worker scope capturing its listeners. */
function fakeScope() {
  const listeners = new Map<string, (event: never) => void>();
  return {
    listeners,
    skipWaiting: vi.fn(),
    clients: { claim: vi.fn() },
    addEventListener(type: string, listener: (event: never) => void) {
      listeners.set(type, listener);
    },
    fire(type: string, event: unknown) {
      listeners.get(type)?.(event as never);
    },
  };
}

describe("installReadCache", () => {
  it("wires the four lifecycle listeners", () => {
    const scope = fakeScope();
    installReadCache(scope, { caches: fakeCaches(), fetch: async () => res() });
    expect([...scope.listeners.keys()].sort()).toEqual(["activate", "fetch", "install", "message"]);
  });

  it("skipWaiting on install and clients.claim on activate", () => {
    const scope = fakeScope();
    installReadCache(scope, { caches: fakeCaches(), fetch: async () => res() });
    scope.fire("install", {});
    expect(scope.skipWaiting).toHaveBeenCalled();
    scope.fire("activate", { waitUntil: () => {} });
    expect(scope.clients.claim).toHaveBeenCalled();
  });

  it("answers a cacheable fetch network-first and ignores a non-read fetch", async () => {
    const scope = fakeScope();
    const caches = fakeCaches();
    installReadCache(scope, { caches, fetch: async () => res(true, "served") });

    let responded: Promise<ResponseLike> | ResponseLike | null = null;
    scope.fire("fetch", { request: req("/projects"), respondWith: (r: Promise<ResponseLike>) => (responded = r) });
    expect(responded).not.toBeNull();
    expect(((await responded!) as ResponseLike & { label: string }).label).toBe("served");

    let touched = false;
    scope.fire("fetch", { request: req("/projects/p/commit", "POST"), respondWith: () => (touched = true) });
    expect(touched).toBe(false); // a mutation is left to the default network handling
  });

  it("drops the cache on the clear message", async () => {
    const scope = fakeScope();
    const caches = fakeCaches();
    caches.buckets.set(READ_CACHE_NAME, new Map());
    installReadCache(scope, { caches, fetch: async () => res() });
    const waits: Promise<unknown>[] = [];
    scope.fire("message", { data: { type: READ_CACHE_CLEAR_MESSAGE }, waitUntil: (p: Promise<unknown>) => waits.push(p) });
    await Promise.all(waits);
    expect(caches.buckets.has(READ_CACHE_NAME)).toBe(false);
  });

  it("ignores an unrelated message", () => {
    const scope = fakeScope();
    const caches = fakeCaches();
    caches.buckets.set(READ_CACHE_NAME, new Map());
    installReadCache(scope, { caches, fetch: async () => res() });
    scope.fire("message", { data: { type: "something-else" }, waitUntil: () => {} });
    expect(caches.buckets.has(READ_CACHE_NAME)).toBe(true);
  });

  it("throws when no CacheStorage is available", () => {
    const scope = fakeScope();
    expect(() => installReadCache(scope, { fetch: async () => res() })).toThrow(/CacheStorage/);
  });
});

describe("page helpers", () => {
  it("serviceWorkerSupported reflects the navigator", () => {
    expect(serviceWorkerSupported(undefined)).toBe(false);
    expect(serviceWorkerSupported({})).toBe(false);
    expect(serviceWorkerSupported({ serviceWorker: { register: async () => ({}) } })).toBe(true);
  });

  it("registerReadCache returns null where unsupported and registers where supported", async () => {
    expect(await registerReadCache("/sw.js", { navigator: {} })).toBeNull();
    const register = vi.fn(async () => ({ scope: "/" }));
    const reg = await registerReadCache("/sw.js", { navigator: { serviceWorker: { register } }, scope: "/app" });
    expect(register).toHaveBeenCalledWith("/sw.js", { scope: "/app" });
    expect(reg).toEqual({ scope: "/" });
  });

  it("clearReadCache messages the controller and purges local read-cache buckets", async () => {
    const postMessage = vi.fn();
    const caches = fakeCaches();
    caches.buckets.set(READ_CACHE_NAME, new Map());
    caches.buckets.set("vellum-read-cache-v0", new Map());
    caches.buckets.set("unrelated", new Map());
    await clearReadCache({ navigator: { serviceWorker: { register: async () => ({}), controller: { postMessage } } }, caches });
    expect(postMessage).toHaveBeenCalledWith({ type: READ_CACHE_CLEAR_MESSAGE });
    expect([...caches.buckets.keys()]).toEqual(["unrelated"]);
  });

  it("clearReadCache is a no-op without a controller or caches", async () => {
    await expect(clearReadCache({ navigator: {} })).resolves.toBeUndefined();
  });
});
