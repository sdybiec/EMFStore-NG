import type { FetchLike } from "@vellum/client";
import type { MemoryVellumServer } from "./memory-server.js";
import { DEFAULT_BRANCH } from "@vellum/client";

/** One captured HTTP call — what the transport actually put on the wire. */
export interface CapturedRequest {
  method: string;
  url: string;
  /** The path, without origin or query string — what a route match keys on. */
  path: string;
  headers: Record<string, string>;
  /** The request body parsed as JSON, or undefined when there was none or it was not JSON (e.g. an NDJSON stream). */
  body: unknown;
  /** The raw request body, verbatim — for asserting on non-JSON bodies. */
  rawBody?: string;
}

/** A canned reply for {@link mockFetch}. */
export interface MockReply {
  status?: number;
  json?: unknown;
  text?: string;
  headers?: Record<string, string>;
}

export interface MockFetch {
  /** Pass this as `VellumClient.open(url, { fetch })`. */
  fetch: FetchLike;
  /** Every request, in order. */
  calls: CapturedRequest[];
  /** The most recent request; throws when none was made, because an empty assertion is a silent pass. */
  last(): CapturedRequest;
}

/**
 * A scripted `fetch`. Pass one {@link MockReply} to answer every call the same way, or a function to script a
 * sequence — a login, then the call under test, then a failure. Every request is recorded, so a test can assert on
 * what went out (a header, an idempotency key, a body) and not only on what came back.
 *
 * Reach for this when the *HTTP shape* is the subject. When the subject is the offline loop, use
 * {@link openTestWorkspace} instead: it runs the real host over {@link MemoryVellumServer}, and asserting on states
 * rather than on request bodies survives a change to the wire format.
 */
export function mockFetch(reply: MockReply | ((call: CapturedRequest, index: number) => MockReply)): MockFetch {
  const calls: CapturedRequest[] = [];
  const fetch: FetchLike = async (input, init) => {
    const captured = capture(input, init);
    calls.push(captured);
    return respond(typeof reply === "function" ? reply(captured, calls.length - 1) : reply);
  };
  return {
    fetch,
    calls,
    last() {
      const call = calls[calls.length - 1];
      if (!call) throw new Error("no fetch calls were captured");
      return call;
    },
  };
}

/** The routes {@link vellumServerFetch} answers, in the order it tries them. */
type Route = (call: CapturedRequest, server: MemoryVellumServer) => MockReply | undefined;

const ROUTES: Route[] = [
  (call) => (call.method === "POST" && call.path === "/login" ? { json: { sessionId: "testkit-session" } } : undefined),
  (call) => (call.method === "POST" && call.path === "/logout" ? { json: {} } : undefined),
  (call) => (call.method === "GET" && call.path === "/readyz" ? { json: { status: "UP" } } : undefined),
  (call, server) => (call.method === "GET" && call.path === "/projects" ? { json: { projects: server.projectIds() } } : undefined),
  (call, server) => {
    const match = /^\/projects\/([^/]+)\/head$/.exec(call.path);
    return match && call.method === "GET" ? { json: { version: server.head(decodeURIComponent(match[1]!)) } } : undefined;
  },
  (call) => {
    const match = /^\/projects\/([^/]+)\/branches$/.exec(call.path);
    return match && call.method === "GET" ? { json: { branches: [DEFAULT_BRANCH] } } : undefined;
  },
  (call) => {
    const match = /^\/projects\/([^/]+)\/(contentType|metamodel)$/.exec(call.path);
    return match && call.method === "GET" ? { json: {} } : undefined;
  },
];

/**
 * A `fetch` that answers the **online** reads a browser app makes — login, the project catalog, per-project head,
 * branches, content type — out of a {@link MemoryVellumServer}, so the catalog a component renders and the workspace
 * it edits are the same server rather than two fixtures that agree only until one is edited.
 *
 * It is not the whole REST surface, and it does not pretend to be: an unrouted path comes back as a 404 naming the
 * method and path, which is a legible failure rather than an empty object that makes a test pass for the wrong
 * reason. Pass `extraRoutes` to answer more, or drop to {@link mockFetch} when the response is the subject.
 */
export function vellumServerFetch(server: MemoryVellumServer, extraRoutes: Route[] = []): MockFetch {
  const calls: CapturedRequest[] = [];
  const routes = [...extraRoutes, ...ROUTES];
  const fetch: FetchLike = async (input, init) => {
    const captured = capture(input, init);
    calls.push(captured);
    for (const route of routes) {
      const reply = route(captured, server);
      if (reply) return respond(reply);
    }
    return respond({
      status: 404,
      json: { message: `testkit server has no route for ${captured.method} ${captured.path}` },
    });
  };
  return {
    fetch,
    calls,
    last() {
      const call = calls[calls.length - 1];
      if (!call) throw new Error("no fetch calls were captured");
      return call;
    },
  };
}

/** Records one outgoing request. */
function capture(input: string, init?: { method?: string; headers?: unknown; body?: unknown }): CapturedRequest {
  const headers: Record<string, string> = {};
  const raw = init?.headers as Record<string, string> | undefined;
  if (raw) for (const [k, v] of Object.entries(raw)) headers[k] = v;
  const rawBody = typeof init?.body === "string" ? init.body : undefined;
  return {
    method: init?.method ?? "GET",
    url: input,
    path: pathOf(input),
    headers,
    body: rawBody === undefined ? undefined : tryJson(rawBody),
    ...(rawBody !== undefined ? { rawBody } : {}),
  };
}

/** Builds the `Response` a reply describes. */
function respond(reply: MockReply): Response {
  const body = reply.text !== undefined ? reply.text : reply.json !== undefined ? JSON.stringify(reply.json) : "";
  return new Response(body, {
    status: reply.status ?? 200,
    headers: { "Content-Type": "application/json", ...(reply.headers ?? {}) },
  });
}

/** The path of a URL, absolute or relative, with the query string dropped. */
function pathOf(url: string): string {
  try {
    return new URL(url).pathname;
  } catch {
    return (url.split("?")[0] ?? url) || "/";
  }
}

/** Parses `text` as JSON, or undefined when it is not one JSON document (e.g. an NDJSON commit stream). */
function tryJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}
