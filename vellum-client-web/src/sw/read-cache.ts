/**
 * Service-worker **read cache** (ADR 0015 phase 1). A **network-first** cache over the *safe, idempotent GET reads* of
 * the Vellum JSON API, so an SPA keeps rendering the last-known catalog / history / project metadata when the network
 * blips or a tab is reloaded offline. Fresh always wins: every matched request goes to the network first, and a
 * successful response is both returned and stored; only when the network *fails* does the cache answer. Anything that
 * is not a safe read — mutations (commit/share/lock/ACL writes), auth (`/login`, `/stream-tickets`), the SSE
 * version-event stream, and the presence WebSocket — is never intercepted, so it always hits the live server.
 *
 * <p>This module is framework-neutral and dependency-free (a service worker cannot import bare specifiers). The
 * strategy, the predicate, and the install wiring are all injectable so they unit-test in Node against fakes; the real
 * service worker calls {@link installReadCache} with its own `self`. The page side registers it with
 * {@link registerReadCache} and drops it on logout with {@link clearReadCache}.
 */

/** Cache name (versioned, so an incompatible change can be rolled by bumping the suffix). */
export const READ_CACHE_NAME = "vellum-read-cache-v1";

/** Prefix every read-cache bucket shares — used to purge superseded versions on activate. */
export const READ_CACHE_PREFIX = "vellum-read-cache";

/** `postMessage({ type })` to the active worker to drop the cache (see {@link clearReadCache}). */
export const READ_CACHE_CLEAR_MESSAGE = "vellum-read-cache:clear";

/** Default entry cap: the read cache holds at most this many responses, evicting least-recently-refreshed ones (ADR 0016 phase 5). */
export const DEFAULT_READ_CACHE_MAX_ENTRIES = 64;

const SEG = "[^/]+";

/**
 * The **allowlist** of cacheable read paths — the safe, idempotent `GET` endpoints of the Vellum HTTP API. Caching is
 * allowlist-driven (not "cache every GET") so a new or unexpected endpoint is never cached by accident. Note `/acl`
 * matches only the project-scoped read (`…/acl`), never the per-user grant writes (`…/acl/{user}`, PUT/DELETE).
 */
export const READ_ENDPOINT_PATTERNS: readonly RegExp[] = [
  /^\/projects$/, // the catalog
  new RegExp(`^/projects/${SEG}/head$`),
  new RegExp(`^/projects/${SEG}/branches$`),
  new RegExp(`^/projects/${SEG}/contentType$`),
  new RegExp(`^/projects/${SEG}/metamodel$`),
  new RegExp(`^/projects/${SEG}/history$`),
  new RegExp(`^/projects/${SEG}/checkout$`),
  new RegExp(`^/projects/${SEG}/checkoutVersion$`),
  new RegExp(`^/projects/${SEG}/changes$`),
  new RegExp(`^/projects/${SEG}/acl$`),
  // Unlike every other entry, this path also serves writes: POST attaches a tag and DELETE removes one, on the
  // same URL. They are excluded by `isCacheableReadRequest`'s method check, which runs before any pattern is
  // consulted — worth stating, because the `/acl` note above separates read from write by *path*, and copying
  // that reasoning to a path whose method is what distinguishes them would cache a mutation.
  new RegExp(`^/projects/${SEG}/tags$`),
];

/** The subset of `Request` the cache reads — so tests need not construct a full DOM `Request`. */
export interface RequestLike {
  method: string;
  url: string;
  headers: { get(name: string): string | null };
}

/** The subset of `Response` the cache reads — a real `Response` satisfies it. */
export interface ResponseLike {
  ok: boolean;
  clone(): ResponseLike;
}

/** The subset of the Cache API the strategy uses (a real `Cache` satisfies it). */
export interface CacheLike {
  match(request: RequestLike | string): Promise<ResponseLike | undefined>;
  put(request: RequestLike | string, response: ResponseLike): Promise<void>;
  /** The cached requests, oldest first (a real `Cache.keys()`). Needed for entry-cap eviction and usage. */
  keys?(): Promise<readonly RequestLike[]>;
  /** Drops one cached request (a real `Cache.delete()`). Needed for entry-cap eviction. */
  delete?(request: RequestLike | string): Promise<boolean>;
}

/** The subset of `CacheStorage` the module uses (a real `caches` satisfies it). */
export interface CacheStorageLike {
  open(cacheName: string): Promise<CacheLike>;
  delete(cacheName: string): Promise<boolean>;
  keys(): Promise<string[]>;
}

/** A `fetch` that takes a request object (as a service worker's does) and resolves a response. */
export type ReadCacheFetch = (request: RequestLike) => Promise<ResponseLike>;

/** Dependencies of the network-first strategy — injected in tests, defaulted from the worker scope in production. */
export interface ReadCacheDeps {
  fetch: ReadCacheFetch;
  caches: CacheStorageLike;
  cacheName?: string;
  /** Max cached responses before least-recently-refreshed eviction; defaults to {@link DEFAULT_READ_CACHE_MAX_ENTRIES}. `0` disables the cap. */
  maxEntries?: number;
}

/**
 * Whether a request is a safe, idempotent read this cache may serve: a `GET` (never a mutation), not the SSE
 * version-event stream (`Accept: text/event-stream`), whose path is on the {@link READ_ENDPOINT_PATTERNS} allowlist.
 * A malformed URL, or any non-listed path, is a miss (passes straight through to the network).
 */
export function isCacheableReadRequest(request: RequestLike): boolean {
  if (request.method.toUpperCase() !== "GET") {
    return false;
  }
  const accept = request.headers.get("Accept") ?? request.headers.get("accept") ?? "";
  if (accept.includes("text/event-stream")) {
    return false;
  }
  let path: string;
  try {
    path = new URL(request.url).pathname;
  } catch {
    return false;
  }
  return READ_ENDPOINT_PATTERNS.some((pattern) => pattern.test(path));
}

/**
 * The **network-first** strategy: go to the network; on a successful (`ok`) response, store a clone and return the
 * original; on a *network failure* (a thrown error — offline/DNS/TLS), fall back to the cached copy if one exists, and
 * otherwise re-throw the network error. A non-`ok` response (404/409/…) is returned as-is and never cached — a stale
 * `head` or `history` would be worse than an honest error, so only genuine network loss triggers the fallback.
 */
export async function readCacheRespond(request: RequestLike, deps: ReadCacheDeps): Promise<ResponseLike> {
  const cacheName = deps.cacheName ?? READ_CACHE_NAME;
  const maxEntries = deps.maxEntries ?? DEFAULT_READ_CACHE_MAX_ENTRIES;
  try {
    const response = await deps.fetch(request);
    if (response.ok) {
      const cache = await deps.caches.open(cacheName);
      await cache.put(request, response.clone());
      await trimReadCache(cache, maxEntries); // hold the cache under its entry cap
    }
    return response;
  } catch (networkError) {
    const cache = await deps.caches.open(cacheName);
    const cached = await cache.match(request);
    if (cached) {
      return cached;
    }
    throw networkError;
  }
}

/**
 * Evicts the least-recently-refreshed entries so the cache holds at most `maxEntries` (ADR 0016 phase 5). A successful
 * network-first `put` re-inserts the request (moving it to the end of `keys()`), so the oldest keys are the ones least
 * recently refreshed — trimming from the front is an access-ordered LRU. A no-op when the cache is within the cap, when
 * `maxEntries` is `0` (cap disabled), or when the backing `Cache` exposes no `keys`/`delete`. Returns how many it
 * evicted.
 */
export async function trimReadCache(cache: CacheLike, maxEntries: number): Promise<number> {
  if (maxEntries <= 0 || !cache.keys || !cache.delete) {
    return 0;
  }
  const keys = await cache.keys();
  const overflow = keys.length - maxEntries;
  if (overflow <= 0) {
    return 0;
  }
  const victims = keys.slice(0, overflow); // oldest first
  for (const victim of victims) {
    await cache.delete(victim);
  }
  return victims.length;
}

/** The read cache's current entry count (page-side introspection, ADR 0016 phase 5). Bytes come from `workspaceUsage`'s `navigator.storage.estimate()`. */
export async function readCacheUsage(
  caches: CacheStorageLike,
  cacheName: string = READ_CACHE_NAME,
): Promise<{ entries: number }> {
  const cache = await caches.open(cacheName);
  const keys = cache.keys ? await cache.keys() : [];
  return { entries: keys.length };
}

/** Deletes every read-cache bucket except the current one — run on `activate` to retire a bumped cache version. */
export async function purgeSupersededCaches(caches: CacheStorageLike, keep: string): Promise<void> {
  const names = await caches.keys();
  await Promise.all(
    names.filter((name) => name.startsWith(READ_CACHE_PREFIX) && name !== keep).map((name) => caches.delete(name)),
  );
}

/** Options for {@link installReadCache} — override the cache name, the predicate, the entry cap, or the injected `fetch`/`caches`. */
export interface ReadCacheOptions {
  cacheName?: string;
  cacheable?: (request: RequestLike) => boolean;
  fetch?: ReadCacheFetch;
  caches?: CacheStorageLike;
  /** Max cached responses before eviction; defaults to {@link DEFAULT_READ_CACHE_MAX_ENTRIES}. `0` disables the cap. */
  maxEntries?: number;
}

/** A service-worker `fetch` event (structural subset). */
export interface FetchEventLike {
  request: RequestLike;
  respondWith(response: Promise<ResponseLike> | ResponseLike): void;
}

/** A service-worker lifecycle / message event (structural subset). */
export interface ExtendableEventLike {
  waitUntil?(promise: Promise<unknown>): void;
  data?: unknown;
}

/** The service-worker global (`self`) surface this module wires (structural subset). */
export interface ServiceWorkerScopeLike {
  addEventListener(type: string, listener: (event: never) => void): void;
  skipWaiting?(): Promise<void> | void;
  clients?: { claim?(): Promise<void> | void };
  caches?: CacheStorageLike;
  fetch?: (request: RequestLike) => Promise<ResponseLike>;
}

/**
 * Wires the read cache onto a service-worker global (`self`): take over as soon as installed (`skipWaiting` + `activate`
 * `clients.claim`), purge superseded cache versions on activate, answer cacheable reads network-first, and drop the
 * cache on a {@link READ_CACHE_CLEAR_MESSAGE}. A real worker calls `installReadCache(self)`; tests pass a fake scope and
 * assert on the registered listeners.
 */
export function installReadCache(scope: ServiceWorkerScopeLike, options: ReadCacheOptions = {}): void {
  const cacheName = options.cacheName ?? READ_CACHE_NAME;
  const cacheable = options.cacheable ?? isCacheableReadRequest;
  const cacheStorage = options.caches ?? scope.caches ?? (globalThis as { caches?: CacheStorageLike }).caches;
  const ambientFetch = (globalThis as unknown as { fetch?: ReadCacheFetch }).fetch;
  const fetchImpl = options.fetch ?? scope.fetch ?? ambientFetch;
  if (!fetchImpl) {
    throw new Error("installReadCache: no fetch available (pass options.fetch)");
  }
  if (!cacheStorage) {
    throw new Error("installReadCache: no CacheStorage available (pass options.caches)");
  }

  scope.addEventListener("install", (() => {
    scope.skipWaiting?.();
  }) as (event: never) => void);

  scope.addEventListener("activate", ((event: ExtendableEventLike) => {
    event.waitUntil?.(purgeSupersededCaches(cacheStorage, cacheName));
    scope.clients?.claim?.();
  }) as (event: never) => void);

  scope.addEventListener("fetch", ((event: FetchEventLike) => {
    if (!cacheable(event.request)) {
      return; // not a safe read — leave it to the default network handling
    }
    event.respondWith(
      readCacheRespond(event.request, {
        fetch: fetchImpl,
        caches: cacheStorage,
        cacheName,
        ...(options.maxEntries !== undefined ? { maxEntries: options.maxEntries } : {}),
      }),
    );
  }) as (event: never) => void);

  scope.addEventListener("message", ((event: ExtendableEventLike) => {
    const data = event.data as { type?: unknown } | null;
    if (data && data.type === READ_CACHE_CLEAR_MESSAGE) {
      event.waitUntil?.(cacheStorage.delete(cacheName));
    }
  }) as (event: never) => void);
}

// ---------------------------------------------------------------------------------------------------------------------
// Page-side helpers (run in the SPA, not the worker).
// ---------------------------------------------------------------------------------------------------------------------

/** The subset of `navigator.serviceWorker` the page helpers use. */
export interface ServiceWorkerContainerLike {
  register(scriptUrl: string, options?: { scope?: string }): Promise<unknown>;
  controller?: { postMessage(message: unknown): void } | null;
}

/** The subset of `navigator` the page helpers use. */
export interface NavigatorLike {
  serviceWorker?: ServiceWorkerContainerLike;
}

function ambientNavigator(): NavigatorLike | undefined {
  return typeof navigator !== "undefined" ? (navigator as unknown as NavigatorLike) : undefined;
}

/** Whether this environment can host a service worker (a `navigator.serviceWorker` is present). */
export function serviceWorkerSupported(nav: NavigatorLike | undefined = ambientNavigator()): boolean {
  return !!nav && !!nav.serviceWorker;
}

/**
 * Registers the read-cache service worker from the page. `scriptUrl` is the URL the app serves the worker at (e.g.
 * `/sw.js`). Resolves to the registration, or `null` where service workers are unavailable (an old browser, a
 * non-secure context, SSR) — so a caller can `await registerReadCache("/sw.js")` unconditionally.
 */
export async function registerReadCache(
  scriptUrl: string,
  options: { scope?: string; navigator?: NavigatorLike } = {},
): Promise<unknown | null> {
  const nav = options.navigator ?? ambientNavigator();
  if (!nav?.serviceWorker) {
    return null;
  }
  return nav.serviceWorker.register(scriptUrl, options.scope ? { scope: options.scope } : undefined);
}

/**
 * Drops the read cache — call on logout so a signed-out browser cannot serve the previous session's reads. Asks the
 * active worker to delete its cache (it owns the `CacheStorage`), and, when the page itself can see the Cache API,
 * deletes every read-cache bucket directly as a belt-and-braces fallback.
 */
export async function clearReadCache(
  options: { navigator?: NavigatorLike; caches?: CacheStorageLike } = {},
): Promise<void> {
  const nav = options.navigator ?? ambientNavigator();
  nav?.serviceWorker?.controller?.postMessage({ type: READ_CACHE_CLEAR_MESSAGE });
  const cacheStorage = options.caches ?? (globalThis as { caches?: CacheStorageLike }).caches;
  if (cacheStorage) {
    const names = await cacheStorage.keys();
    await Promise.all(names.filter((name) => name.startsWith(READ_CACHE_PREFIX)).map((name) => cacheStorage.delete(name)));
  }
}
