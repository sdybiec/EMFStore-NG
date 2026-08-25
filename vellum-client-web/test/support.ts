import type { FetchLike } from "../src/transport.js";

/** One captured HTTP call — what the transport actually put on the wire. */
export interface Captured {
  method: string;
  url: string;
  headers: Record<string, string>;
  /** The request body parsed as JSON, or undefined if there was none or it was not JSON (e.g. an NDJSON stream). */
  body: unknown;
  /** The raw request body string, verbatim — for asserting on non-JSON bodies like the NDJSON commit stream. */
  rawBody?: string;
}

/** A canned server reply for {@link mockFetch}. */
export interface Reply {
  status?: number;
  json?: unknown;
  text?: string;
  headers?: Record<string, string>;
}

export interface MockFetch {
  fetch: FetchLike;
  calls: Captured[];
  /** The single most recent captured call (throws if none). */
  last(): Captured;
}

/**
 * A `fetch` stub for tests. Pass either a single {@link Reply} (used for every call) or a function that returns a reply
 * per call, so a test can script a sequence (e.g. login then a gateway call). Records every request for assertions.
 */
export function mockFetch(replyOrFn: Reply | ((call: Captured, index: number) => Reply)): MockFetch {
  const calls: Captured[] = [];
  const fetch: FetchLike = async (input, init) => {
    const headers: Record<string, string> = {};
    const raw = init?.headers as Record<string, string> | undefined;
    if (raw) for (const [k, v] of Object.entries(raw)) headers[k] = v;
    const bodyText = typeof init?.body === "string" ? init.body : undefined;
    const captured: Captured = {
      method: init?.method ?? "GET",
      url: input,
      headers,
      body: bodyText ? tryJson(bodyText) : undefined,
      ...(bodyText !== undefined ? { rawBody: bodyText } : {}),
    };
    calls.push(captured);
    const reply = typeof replyOrFn === "function" ? replyOrFn(captured, calls.length - 1) : replyOrFn;
    const status = reply.status ?? 200;
    const bodyOut =
      reply.text !== undefined ? reply.text : reply.json !== undefined ? JSON.stringify(reply.json) : "";
    return new Response(bodyOut, {
      status,
      headers: { "Content-Type": "application/json", ...(reply.headers ?? {}) },
    });
  };
  return {
    fetch,
    calls,
    last() {
      const call = calls[calls.length - 1];
      if (!call) throw new Error("no fetch calls captured");
      return call;
    },
  };
}

/** Parses `text` as JSON, or returns undefined if it is not a single JSON document (e.g. an NDJSON stream body). */
function tryJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}

/** A fixed correlation id so header assertions are deterministic. */
export const fixedCorrelation = () => "test-correlation";
